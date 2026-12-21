// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.core.muse.MuseJson
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private var reviewPassed = 0
private inline fun reviewTest(name: String, block: () -> Unit) { block(); reviewPassed++; println("PASS v15-review $name") }
private fun reviewRecording(n: Int = 32_000, reason: StopReason = StopReason.USER_STOP): PttRecording {
    val pcm = PttRecorder(); pcm.append(ShortArray(n) { 600 }); return pcm.finish(reason)
}
private fun reviewUi(p: PttProbeSnapshot, compact: Boolean = false) = UiState.derive(
    UiInput(paired = true, linkConnected = true, mode = UiMode.PTT, pttProbe = p, compact = compact))
private class ReviewClock : PttWait {
    var ms = 0L
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        repeat(12) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        ms += timeoutMs
        return events.tryReceive().getOrNull()
    }
}
private class ReviewTransport(private val mode: String) : PttTransport {
    var bodyRef: ByteArray? = null
    var emit: (PttSignal) -> Unit = {}
    var closes = 0
    override suspend fun subscribe(emit: (PttSignal) -> Unit) {
        if (mode == "subscribeException") throw RuntimeException("CANARY_EXCEPTION")
        this.emit = emit; emit(PttSignal.Opened(200))
    }
    override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply? {
        bodyRef = body
        check(body.any { it != 0.toByte() })
        if (mode == "sendException") throw RuntimeException("CANARY_EXCEPTION")
        if (mode == "cancel") awaitCancellation()
        progress(1, 1, true)
        if (mode == "rejected") return HttpReply(413, "CANARY_SERVER_BODY".toByteArray())
        if (mode == "unknown") return null
        if (mode == "events") {
            fun event(name: String, payload: String) = PttSignal.Event(MuseJson.parse(
                """{"type":"event","event":"$name","payload":$payload}""".toByteArray())!!.jsonObject)
            emit(event("message.user", """{"session_id":"CANARY_SESSION","message_id":"CANARY_USER"}"""))
            emit(event("agent.status", """{"session_id":"CANARY_SESSION","parent_message_id":"CANARY_USER","activity_code":"working","activity_text":"CANARY_ACTIVITY"}"""))
            emit(event("delta.text_append", """{"session_id":"CANARY_SESSION","message_id":"CANARY_REPLY_ID","parent_message_id":"CANARY_USER","text":"CANARY_REPLY"}"""))
            emit(event("message.assistant", """{"session_id":"CANARY_SESSION","message_id":"CANARY_REPLY_ID","parent_message_id":"CANARY_USER","display_text":"CANARY_REPLY"}"""))
            emit(event("delta.message_done", """{"session_id":"CANARY_SESSION","message_id":"CANARY_REPLY_ID","parent_message_id":"CANARY_USER","display_text":"CANARY_REPLY"}"""))
            emit(event("task.status", """{"session_id":"CANARY_SESSION","parent_message_id":"CANARY_USER","status":"completed"}"""))
        }
        return HttpReply(200, """{"message_id":"CANARY_USER","session_id":"CANARY_SESSION"}""".toByteArray())
    }
    override fun alive() = true
    override suspend fun close() { closes++ }
}

fun main() = runBlocking {
    for (scenario in listOf("body", "focusDenied", "bluetooth", "partialAcquire", "fallback")) reviewTest("F1 route ownership $scenario") {
        val route = PttRouteLease(); var changes = 0; var releases = 0
        if (scenario !in listOf("body", "focusDenied")) {
            runCatching { route.acquire { changes++; if (scenario == "partialAcquire") error("synthetic") } }
            if (scenario == "fallback") route.release { releases++ }
        }
        route.release { releases++ }; route.release { releases++ }
        check(releases == changes && releases == if (scenario in listOf("body", "focusDenied")) 0 else 1)
    }
    reviewTest("F1 Android cleanup only releases its route lease") {
        val adapter = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        check("route.acquire { manager.mode = AudioManager.MODE_IN_COMMUNICATION }" in adapter)
        check("private fun releaseRoute() = route.release {" in adapter)
        check("records.close()\n            releaseRoute()" in adapter)
    }
    for (requested in listOf(PttRoute.BODY, PttRoute.BLUETOOTH)) reviewTest("F2 delayed body route requested=$requested") {
        val s = PttRecordingSession { 0 }; val id = s.begin(requested == PttRoute.BLUETOOTH)!!
        var d = RecordingDiagnostics(requestedRoute = requested).withDevice(PttDeviceType.NONE)
        s.recording(id, d); check(reviewUi(s.snapshot).orbSub == "録音経路を確認中")
        d = d.withDevice(PttDeviceType.BUILTIN); s.recording(id, d)
        check(s.snapshot.recording.routedDeviceType == PttDeviceType.BUILTIN && s.snapshot.recording.actualRoute == PttRoute.BODY)
        check(reviewUi(s.snapshot).orbSub == if (requested == PttRoute.BLUETOOTH) "本体（BTからフォールバック）" else "本体")
        check(reviewRecording().diagnostics.durationMs == 2000L)
    }
    for (device in listOf(PttDeviceType.SCO, PttDeviceType.BLE)) reviewTest("F2 delayed BT route $device") {
        check(RecordingDiagnostics().withDevice(device).actualRoute == PttRoute.BLUETOOTH)
    }
    reviewTest("F2 Android route diagnostics refresh after read before warmup discard") {
        val adapter = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        val readLoop = adapter.substringAfter("val n = audio.read(chunk").substringBefore("pcm.append(chunk, n)")
        check("if (diagnostics.actualRoute == PttRoute.UNKNOWN)" in readLoop)
        check("diagnostics = diagnostics.withDevice(deviceType(audio.routedDevice?.type))" in readLoop)
        check(readLoop.indexOf("withDevice") < readLoop.indexOf("< warmup"))
        check("onProgress(diagnostics.copy(durationMs = pcm.durationMs))" in adapter)
    }
    reviewTest("F3 recorder owner detaches after native cleanup without action queue") {
        val owner = PttWorkerSlot<Any>(); val token = Any(); owner.attach(token)
        val entered = CountDownLatch(1); val allowRelease = CountDownLatch(1); val finished = CountDownLatch(1)
        val freed = AtomicBoolean(false)
        val thread = Thread {
            try { entered.countDown(); check(allowRelease.await(2, TimeUnit.SECONDS)) }
            finally { freed.set(true); owner.finish(token); finished.countDown() }
        }
        thread.start(); check(entered.await(2, TimeUnit.SECONDS))
        check(owner.current === token && !freed.get())
        allowRelease.countDown(); check(finished.await(2, TimeUnit.SECONDS)); thread.join()
        check(owner.current == null && freed.get())
    }
    reviewTest("F3 Android and Service teardown wiring") {
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        val adapter = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        check("while (pttRecorder != null || pttProbe != null)" in service)
        check("finally { pttRecorderOwner.finish(recorder) }" in service)
        check("AndroidPttRecorder(applicationContext," in service && "context.applicationContext" in adapter)
        check("finally { runCatching { context.unregisterReceiver(receiver) } }" in adapter)
    }
    reviewTest("F4 stale worker cannot clear replacement exclusion") {
        val owner = PttWorkerSlot<Any>(); val old = Any(); val next = Any()
        owner.attach(old); owner.attach(next)
        check(!owner.finish(old) && owner.current === next)
        check(owner.finish(next) && owner.current == null && !owner.finish(next))
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        check("private val probeActive get() = pttSession.snapshot.active || pttRecorder != null || pttProbe != null" in service)
        check("probeActive = false" !in service)
    }
    for (compact in listOf(false, true)) for (status in listOf(400, 408, 413, 429, 503)) reviewTest("F5 rejection action and copy status=$status compact=$compact") {
        val p = PttProbeSnapshot(PttPhase.RETRY_PENDING, result = PttResult.SEND_REJECTED,
            diagnostics = PttDiagnostics(ackStatus = status))
        val ui = reviewUi(p, compact); val permanent = status in listOf(400, 413)
        check(ui.pttPrimaryAction == if (permanent) PttPrimaryAction.DISCARD else PttPrimaryAction.RETRY)
        check(ui.showPttDiscard == !permanent && ui.orbEnabled)
        check("未送信" !in ui.auxText)
        check(if (permanent) "録り直してください" in ui.auxText && "再送" !in ui.auxText else "再送する／破棄する" in ui.auxText)
    }
    reviewTest("F5 pre-subscribe link loss is consistently unsent") {
        val p = PttProbeSnapshot(PttPhase.RETRY_PENDING, result = PttResult.LINK_LOST)
        val ui = reviewUi(p)
        check(!p.retryMayDuplicate && ui.capsuleText == "接続できていません（未送信）")
        check("未送信" in ui.auxText && "チャットを確認" !in ui.capsuleText)
    }
    reviewTest("F5 Activity uses the explicit primary action and discard-only cover controls") {
        val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        check("when (ui.pttPrimaryAction)" in activity)
        check("PttPrimaryAction.DISCARD -> action(MuseLinkService.PTT_DISCARD)" in activity)
        check("PttPrimaryAction.RETRY -> retryPtt()" in activity)
        check("orbSlot.addView(pttControls" in activity && "pttCancel = button" !in activity)
        check("pttControls.visibility = if (state.showPttDiscard) View.VISIBLE else View.INVISIBLE" in activity)
        // v0.17's labeled left/right mode buttons share the same guarded reset path.
        check("call = button(\"通話モード\") { changeMode(UiMode.CALL) }" in activity)
        check("ptt = button(\"PTTモード\") { changeMode(UiMode.PTT) }" in activity)
        val changeMode = activity.substringAfter("private fun changeMode(").substringBefore("private fun beginAutomaticPtt")
        check("action(MuseLinkService.PTT_DISCARD); app.status.clearPttResult()" in changeMode)
        check("pttAllowsAutomaticCall(mode, app.status.pttProbe.value)" in activity)
    }
    reviewTest("F6 resource stop and release cannot overlap") {
        val inStop = CountDownLatch(1); val continueStop = CountDownLatch(1)
        val released = AtomicBoolean(false); val stopping = AtomicBoolean(false); val overlap = AtomicBoolean(false)
        val resource = PttCaptureResource<Any>({
            check(!released.get()); stopping.set(true); inStop.countDown()
            check(continueStop.await(2, TimeUnit.SECONDS)); stopping.set(false)
        }, { if (stopping.get()) overlap.set(true); released.set(true) })
        resource.install(Any())
        val stopper = Thread { resource.unblock() }; stopper.start()
        check(inStop.await(2, TimeUnit.SECONDS))
        val closer = Thread { resource.close() }; closer.start()
        check(!released.get()); continueStop.countDown(); stopper.join(2000); closer.join(2000)
        check(!stopper.isAlive && !closer.isAlive && released.get() && !overlap.get())
        resource.unblock(); resource.close()
    }
    reviewTest("F6 stop failure still releases exactly once") {
        var releases = 0
        val resource = PttCaptureResource<Any>({ error("synthetic") }, { releases++ })
        resource.install(Any()); resource.unblock(); resource.close(); resource.close()
        check(releases == 1)
    }
    for (ms in listOf(100L, 160L)) reviewTest("F6 cue drain and stabilization duration=$ms") {
        check(PttCaptureTiming.toneLifetime(ms) >= ms + 350)
        check(PttCaptureTiming.toneLifetime(ms) + PttCaptureTiming.STABILIZE_MS >= ms + 500)
        val adapter = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        check("Thread.sleep(PttCaptureTiming.toneLifetime(ms.toLong()))" in adapter)
        check("return PttCaptureTiming.toneLifetime(ms.toLong())" in adapter)
        check("records.close()" in adapter && "fun unblock() = records.unblock()" in adapter)
    }
    for (preparing in listOf(false, true)) reviewTest("F7 interrupted recording stays busy until cleanup preparing=$preparing") {
        val s = PttRecordingSession { 0 }; val id = s.begin(false)!!
        if (!preparing) s.recording(id, RecordingDiagnostics(durationMs = 1200))
        check(s.interruptRecording(id) && s.snapshot.phase == PttPhase.CANCELLING && s.snapshot.active)
        val ui = reviewUi(s.snapshot)
        check(!ui.orbEnabled && !ui.settingsEnabled && !ui.modeSwitchEnabled && !ui.autoSwitchEnabled)
        check(s.begin(false) == null && !s.retry(id))
        val wav = reviewRecording().wav!!
        check(!s.captured(id, PttRecording(wav, RecordingDiagnostics())))
        check(wav.all { it == 0.toByte() } && s.wav(id) == null)
        check(!s.snapshot.active && s.snapshot.recording.recordOutcome == RecordOutcome.ABORTED)
        val next = s.begin(false)!!; check(!s.interruptRecording(id) && s.snapshot.sessionId == next)
    }
    reviewTest("F7 rejected queued start releases FGS reservation and microphone flag") {
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        val pttPromote = service.substringAfter("} else if (action == PTT_PROBE) {").substringBefore("} else if (action == PTT_RETRY) {")
        check("foreground.capture(true)" in pttPromote && "if (!app.status.running.value) stopSelf()" in pttPromote)
        check("startReservation.release(PttStartReservation.Owner.PTT)" in pttPromote)
        val fg = gg.neighbor.musedive.core.ui.ForegroundState { false }
        check(!fg.capture(true) && !fg.types.microphone && !fg.types.media)
        check("finally { releaseStartReservation(action); releaseUnusedPttForeground(action) }" in service)
        check("if (queued.isFailure) { releaseStartReservation(action); releaseUnusedPttForeground(action) }" in service)
        check("action in setOf(PTT_PROBE, PTT_RETRY) && pttRecorder == null" in service)
    }
    reviewTest("F8 replacing and cancelling TTL prevents stale queued expiry") {
        var now = 0L; val sleeps = mutableListOf<CompletableDeferred<Unit>>()
        val queued = mutableListOf<() -> Unit>(); var expired = 0; var cancelled = 0
        val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val timer = PttExpiryTimer(timerScope, { now }, {
            val gate = CompletableDeferred<Unit>(); sleeps.add(gate)
            try { gate.await() } finally { cancelled++ }
        })
        timer.schedule(100, queued::add) { expired++ }
        timer.schedule(200, queued::add) { expired += 10 }
        check(cancelled == 1 && sleeps.size == 2)
        now = 200; sleeps.last().complete(Unit); check(queued.size == 1)
        timer.cancel(); queued.removeAt(0)(); check(expired == 0 && cancelled == 2)
        timer.schedule(300, queued::add) { expired++ }
        now = 300; sleeps.last().complete(Unit); queued.removeAt(0)(); check(expired == 1)
        timer.cancel(); timerScope.cancel()
    }
    for (reason in listOf(PttResult.CANCELLED, PttResult.LINK_LOST)) reviewTest("F8 terminal diagnostic survives discarded UI reason=$reason") {
        val s = PttRecordingSession { 0 }; s.begin(false); s.discard()
        val out = PttProbeSnapshot(PttPhase.FINISHED, result = reason,
            diagnostics = PttDiagnostics(sentChunks = 3, totalChunks = 7, replyMessages = 2))
        val log = pttResultDiagnostic(out, 4)
        check(s.snapshot.result == null && "resultCategory=$reason" in log && "sentChunks=3" in log && "retryCount=4" in log)
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        check("pttResultDiagnostic(out, retryCount)" in service && "val out = probe.snapshot" in service)
        check("pttExpiry.cancel()" in service && "pttExpiry.schedule(deadline" in service)
    }
    for (compact in listOf(false, true)) reviewTest("F9 nonempty reply success and summary compact=$compact") {
        val ui = reviewUi(PttProbeSnapshot(PttPhase.COMPLETED, result = PttResult.OK_REPLY,
            diagnostics = PttDiagnostics(replyMessages = 2, replyChars = 12, totalMs = 3500)), compact)
        check(ui.capsuleText == "返信が届きました" && "返信 2件・12文字・3.5秒" in ui.auxText)
        check(ui.pttPrimaryAction == PttPrimaryAction.RECORD)
    }
    for ((result, status, chunks, duplicate) in listOf(
        listOf(PttResult.LINK_LOST, null, 0, false), listOf(PttResult.LINK_LOST, 200, 0, true),
        listOf(PttResult.LINK_LOST, null, 1, true), listOf(PttResult.SEND_UNKNOWN, null, 0, true),
        listOf(PttResult.ACK_INVALID, 200, 1, true), listOf(PttResult.SEND_REJECTED, 200, 1, false)
    )) reviewTest("F9 duplicate warning boundary result=$result status=$status chunks=$chunks") {
        val p = PttProbeSnapshot(PttPhase.RETRY_PENDING, result = result as PttResult,
            diagnostics = PttDiagnostics(subscribeStatus = status as Int?, totalChunks = chunks as Int))
        check(p.retryMayDuplicate == duplicate)
        check(("二重投稿" in reviewUi(p).auxText) == duplicate)
    }
    val allowed = PttStartConditions(true, true, true, false, false, false, false, false)
    reviewTest("F9 start conditions all valid") { check(allowed.allowed) }
    val blocked = listOf(allowed.copy(paired = false), allowed.copy(linkConnected = false), allowed.copy(registered = false),
        allowed.copy(voiceBusy = true), allowed.copy(pairing = true), allowed.copy(probeBusy = true),
        allowed.copy(autoGrace = true), allowed.copy(coolingDown = true))
    for ((index, value) in blocked.withIndex()) reviewTest("F9 each start condition blocks $index") { check(!value.allowed) }
    for (samples in listOf(0, 1, 23_999)) reviewTest("F9 short cancel wins length check samples=$samples") {
        val recording = reviewRecording(samples, StopReason.USER_CANCEL)
        check(recording.wav == null && recording.diagnostics.recordOutcome == RecordOutcome.CANCELED)
    }
    for (mode in listOf("events", "subscribeException", "sendException", "rejected", "unknown", "cancel")) {
        val clock = ReviewClock(); val transport = ReviewTransport(mode); val logs = mutableListOf<String>(); val surfaces = mutableListOf<String>()
        val s = PttRecordingSession { clock.ms }; val id = s.begin(false)!!
        s.captured(id, reviewRecording())
        val probe = PttProbe(transport, "CANARY_DEVICE_ID", now = { clock.ms }, wait = clock,
            onEvent = logs::add, onSnapshot = { p ->
                s.probe(id, p); surfaces.add(p.toString()); surfaces.add(s.snapshot.toString())
                surfaces.add(reviewUi(s.snapshot).toString()); surfaces.add(reviewUi(s.snapshot, true).toString())
            })
        val out = probe.runWithWav({ s.wav(id) ?: error("expired") }, onAcknowledged = { s.acknowledge(id) })
        logs.add(pttResultDiagnostic(out, 0)); surfaces.add(reviewUi(s.snapshot).toString())
        reviewTest("F9 private events IDs and exception messages absent mode=$mode") {
            check((logs + surfaces).none { "CANARY" in it || "data_base64" in it || "activity_text" in it })
            check(transport.closes == 1)
            if (mode == "events") check(out.result == PttResult.OK_REPLY && out.diagnostics.replyChars > 0 && out.diagnostics.eventCount == 6)
            if (mode.endsWith("Exception")) check(out.result == PttResult.INTERNAL && logs.any { "ERROR_RuntimeException" in it })
        }
        if (mode != "subscribeException") reviewTest("F10 upload buffer erased after send mode=$mode") {
            check(transport.bodyRef != null && transport.bodyRef!!.all { it == 0.toByte() })
        }
        s.discard()
    }
    for (ready in listOf(0L, 500L, 2950L, 3000L)) reviewTest("F10 route verification grace ready=$ready") {
        val deadline = PttCaptureTiming.routeDeadline(0, ready)
        check(deadline >= 3000 && deadline - ready >= 500)
    }
    reviewTest("F10 grace and upload erasure are wired into Android and worker") {
        val adapter = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        val probe = File("src/gg/neighbor/musedive/core/link/PttProbe.kt").readText()
        check("val deadline = PttCaptureTiming.routeDeadline(began, SystemClock.elapsedRealtime())" in adapter)
        check("finally { body?.fill(0) }" in probe)
        check(probe.indexOf("var body: ByteArray? = null") < probe.indexOf("val payload = PttProtocol.voiceBody"))
    }
    println("PASS: $reviewPassed v0.15 review checks. Synthetic resources and transport only.")
}
