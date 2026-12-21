// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.JsonObject
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

private var count18 = 0
private fun v18(name: String, block: () -> Unit) {
    try { block() } catch (e: Throwable) { throw AssertionError("v18 $name", e) }
    count18++; println("PASS v18 $name")
}
private fun visible18(u: UiState) = listOf(u.capsuleText, u.metaText, u.orbLabel, u.orbSub,
    u.auxText, u.endLabel, u.autoHintText)

private fun cueFrequency18(pcm: ShortArray): Double {
    // Measure positive-going zero crossings only in the steady part of one burst.
    val crossings = (81 until pcm.size - 80).filter { pcm[it - 1] <= 0 && pcm[it] > 0 }
    check(crossings.size >= 10)
    return (crossings.size - 1) * 16_000.0 / (crossings.last() - crossings.first())
}

private fun cueFade18(pcm: ShortArray, frequency: Int, amplitude: Int) {
    // Remove the carrier to inspect the envelope; skip near-zero carrier samples.
    for (fromEnd in listOf(false, true)) {
        var previous = -1.0
        for (distance in 0..80) {
            val i = if (fromEnd) pcm.lastIndex - distance else distance
            val carrier = abs(sin(2 * Math.PI * frequency * i / 16_000))
            if (carrier < .2) continue
            val gain = abs(pcm[i].toInt()) / (amplitude * carrier)
            check(abs(gain - distance / 80.0) < .002)
            check(gain >= previous)
            previous = gain
        }
    }
}

private data class CueRejection18(val reason: StopReason, val samples: Int, val level: Int, val outcome: RecordOutcome)

private fun cueChecks18() {
    for ((kind, size, amplitude) in listOf(Triple(PttCueKind.START, 4160, 16000),
        Triple(PttCueKind.RECORD_END, 3040, 9000), Triple(PttCueKind.COMPLETE, 2560, 3000))) {
        val pcm = PttCuePcm.generate(kind)
        v18("cue length peak bounds and endpoints $kind") {
            check(PttCuePcm.SAMPLE_RATE_HZ == 16_000 && pcm.size == size)
            check(kind.durationMs * 16 == size)
            check(pcm.maxOf { abs(it.toInt()) } in amplitude - 2..amplitude)
            check(pcm.all { abs(it.toInt()) <= amplitude })
            check(pcm.first() == 0.toShort() && pcm.last() == 0.toShort())
        }
        val bursts = when (kind) {
            PttCueKind.RECORD_END -> listOf(pcm.copyOfRange(0, 1120), pcm.copyOfRange(1920, 3040))
            // v0.31: START begins with a 160ms silent pre-roll before the burst.
            PttCueKind.START -> listOf(pcm.copyOfRange(2560, 4160))
            else -> listOf(pcm)
        }
        val hz = if (kind == PttCueKind.COMPLETE) 440 else 880
        for ((index, burst) in bursts.withIndex()) {
            v18("cue zero crossing frequency $kind burst=$index") {
                check(abs(cueFrequency18(burst) - hz) < 2.0)
            }
            v18("cue independent fade endpoints and envelope $kind burst=$index") {
                check(burst.first() == 0.toShort() && burst.last() == 0.toShort())
                check(burst[1] > 0)
                cueFade18(burst, hz, amplitude)
            }
        }
        if (kind == PttCueKind.RECORD_END) v18("record end exact silence and phase reset") {
            val silence = pcm.copyOfRange(1120, 1920)
            check(silence.size == 800 && silence.all { it == 0.toShort() })
            check(bursts[0].contentEquals(bursts[1]))
        }
    }
    for (outcome in RecordOutcome.entries) for (enabled in listOf(false, true)) for (active in listOf(false, true))
        v18("record end outcome and setting $outcome enabled=$enabled active=$active") {
            check(PttCuePolicy.recordEnd(outcome, enabled, active) ==
                if (outcome == RecordOutcome.OK && enabled && active) PttCueKind.RECORD_END else null)
        }
    for (route in PttRoute.entries)
        v18("start and record end usage $route") {
            // PttTones uses this same selection for every cue kind, from the recorded actualRoute.
            check(PttCuePolicy.usage(route) == if (route == PttRoute.BLUETOOTH) 2 else 1)
        }

    for (reason in listOf(StopReason.USER_STOP, StopReason.SILENCE_AUTO, StopReason.MAX_DURATION))
        v18("captured sends valid recording $reason") {
            val s = PttRecordingSession { 0L }
            val id = s.begin(false)!!
            check(s.acceptsCapture(id) && !s.acceptsCapture(id - 1))
            s.recording(id, RecordingDiagnostics())
            check(s.acceptsCapture(id))
            val r = PttRecorder(stop = s.stop)
            when (reason) {
                StopReason.SILENCE_AUTO -> {
                    r.append(ShortArray(1600)) // Establish the existing detector's quiet-room floor.
                    r.append(ShortArray(4800) { 1000 }); r.append(ShortArray(64_000))
                    check(s.stop.reason() == StopReason.SILENCE_AUTO)
                }
                StopReason.MAX_DURATION -> {
                    r.append(ShortArray(PttRecorder.MAX_SAMPLES) { 1000 }); check(r.full)
                    check(s.request(id, StopReason.MAX_DURATION))
                }
                else -> { r.append(ShortArray(32_000) { 1000 }); check(s.request(id, reason)) }
            }
            val result = r.finish(s.stop.reason()!!)
            check(result.diagnostics.recordOutcome == RecordOutcome.OK)
            check(result.diagnostics.stopReason == reason)
            if (reason == StopReason.MAX_DURATION) check(result.diagnostics.durationMs == 55_000L)
            check(PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, true, s.acceptsCapture(id)) == PttCueKind.RECORD_END)
            check(s.captured(id, result) && s.snapshot.phase == PttPhase.SENDING)
            check(!s.acceptsCapture(id))
            check(s.wav(id) === result.wav)
            s.discard(); check(result.wav!!.all { it == 0.toByte() })
        }
    for ((reason, size, level, expected) in listOf(
        CueRejection18(StopReason.USER_STOP, 16_000, 1000, RecordOutcome.TOO_SHORT),
        CueRejection18(StopReason.USER_STOP, 32_000, 0, RecordOutcome.SILENT),
        CueRejection18(StopReason.USER_CANCEL, 32_000, 1000, RecordOutcome.CANCELED),
        CueRejection18(StopReason.NO_SPEECH_AUTO_CANCEL, 160_000, 0, RecordOutcome.CANCELED))) {
        v18("captured rejects recording $reason $expected") {
            val s = PttRecordingSession { 0L }
            val automatic = reason == StopReason.NO_SPEECH_AUTO_CANCEL
            val id = s.begin(false, automatic)!!
            val r = PttRecorder(automatic = automatic, stop = s.stop)
            r.append(ShortArray(size) { level.toShort() })
            if (automatic) check(s.stop.reason() == reason) else check(s.request(id, reason))
            val result = r.finish(s.stop.reason()!!)
            check(result.diagnostics.recordOutcome == expected && result.wav == null)
            check(PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, true) == null)
            check(!s.captured(id, result) && !s.snapshot.hasPendingWav && s.snapshot.phase == PttPhase.IDLE)
        }
    }
    v18("QUIT aborts capture and prevents send and record end cue") {
        val s = PttRecordingSession { 0L }; val id = s.begin(true)!!
        val r = PttRecorder(stop = s.stop); r.append(ShortArray(32_000) { 1000 })
        check(s.discard())
        val result = r.finish(s.stop.reason()!!)
        check(result.diagnostics.stopReason == StopReason.ABORT && result.diagnostics.recordOutcome == RecordOutcome.ABORTED)
        check(result.wav == null && PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, true) == null)
        check(!s.captured(id, result) && !s.snapshot.hasPendingWav)
    }
    for (replacement in listOf(false, true)) v18("QUIT rejects already finished WAV stale=$replacement") {
        val s = PttRecordingSession { 0L }; val id = s.begin(false)!!
        val r = PttRecorder(stop = s.stop); r.append(ShortArray(32_000) { 1000 })
        check(s.request(id, StopReason.USER_STOP))
        val result = r.finish(s.stop.reason()!!)
        check(result.diagnostics.recordOutcome == RecordOutcome.OK)
        s.discard()
        check(s.stop.reason() == StopReason.USER_STOP)
        if (replacement) check(s.begin(false) != null)
        check(!s.acceptsCapture(id))
        check(PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, true, s.acceptsCapture(id)) == null)
        check(!s.captured(id, result) && result.wav!!.all { it == 0.toByte() })
        check(!s.snapshot.hasPendingWav)
    }
    for (recording in listOf(false, true))
        for (reason in listOf(StopReason.USER_STOP, StopReason.SILENCE_AUTO, StopReason.MAX_DURATION))
            v18("interrupt suppresses record end after winning stop $reason recording=$recording") {
                val s = PttRecordingSession { 0L }; val id = s.begin(true)!!
                if (recording) s.recording(id, RecordingDiagnostics())
                val r = PttRecorder(stop = s.stop); r.append(ShortArray(32_000) { 1000 })
                check(s.request(id, reason))
                // Interruption while finish/close is pending cannot replace the first stop reason.
                check(s.interruptRecording(id) && s.snapshot.phase == PttPhase.CANCELLING)
                val result = r.finish(s.stop.reason()!!)
                check(s.stop.reason() == reason && result.diagnostics.recordOutcome == RecordOutcome.OK)
                check(!s.acceptsCapture(id))
                check(PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, true, s.acceptsCapture(id)) == null)
                check(!s.captured(id, result) && result.wav!!.all { it == 0.toByte() })
                check(s.snapshot.phase == PttPhase.IDLE && !s.acceptsCapture(id))
            }
    for (kind in PttCueKind.entries) for (route in PttRoute.entries)
        v18("only BT record end holds route $kind $route") {
            val step = PttCuePolicy.recordEndRouteWaitMs(kind, route, 0L, true, StopReason.USER_STOP)
            check(step == if (kind == PttCueKind.RECORD_END && route == PttRoute.BLUETOOTH) 10L else 0L)
        }
    for (reason in listOf(null) + StopReason.entries)
        v18("BT record end route wait stop gate $reason") {
            val step = PttCuePolicy.recordEndRouteWaitMs(PttCueKind.RECORD_END, PttRoute.BLUETOOTH, 20L, true, reason)
            check(step == if (reason in listOf(null, StopReason.USER_STOP, StopReason.SILENCE_AUTO, StopReason.MAX_DURATION)) 10L else 0L)
            check(PttCuePolicy.recordEndRouteWaitMs(PttCueKind.RECORD_END, PttRoute.BLUETOOTH, 20L, false, reason) == 0L)
        }
    v18("BT record end wait has duration plus 60ms limit and at most 10ms steps") {
        for (elapsed in -1L..260L) {
            val step = PttCuePolicy.recordEndRouteWaitMs(PttCueKind.RECORD_END, PttRoute.BLUETOOTH, elapsed, true, StopReason.USER_STOP)
            check(step == (250L - elapsed.coerceAtLeast(0L)).coerceIn(0L, 10L))
        }
        check(PttCuePolicy.recordEndRouteWaitMs(PttCueKind.RECORD_END, PttRoute.BLUETOOTH, Long.MAX_VALUE, true, null) == 0L)
        var elapsed = 0L
        while (true) {
            val step = PttCuePolicy.recordEndRouteWaitMs(PttCueKind.RECORD_END, PttRoute.BLUETOOTH, elapsed, true, StopReason.SILENCE_AUTO)
            if (step == 0L) break
            elapsed += step
            check(elapsed <= 250L)
        }
        check(elapsed == PttCueKind.RECORD_END.durationMs + 60L)
    }
    for (quit in listOf(false, true)) v18("BT route hold exits on session interruption quit=$quit") {
        val s = PttRecordingSession { 0L }; val id = s.begin(true)!!
        check(s.request(id, StopReason.USER_STOP))
        var elapsed = 0L
        while (true) {
            if (elapsed == 30L) {
                if (quit) check(s.discard()) else check(s.interruptRecording(id))
            }
            val step = PttCuePolicy.recordEndRouteWaitMs(PttCueKind.RECORD_END, PttRoute.BLUETOOTH,
                elapsed, s.acceptsCapture(id), s.stop.reason())
            if (step == 0L) break
            elapsed += step
            check(elapsed <= 30L)
        }
        check(elapsed == 30L && s.stop.reason() == StopReason.USER_STOP)
    }
    val android = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    v18("record end runs after finish and mic close before route release") {
        val tail = android.substringAfter("val result = pcm.finish(").substringBefore("private fun bodyInput")
        val close = tail.indexOf("records.close()")
        val select = tail.indexOf("PttCuePolicy.recordEnd(result.diagnostics.recordOutcome, cues, sessionActive())")
        val play = tail.indexOf("PttTones.play(kind, result.diagnostics.actualRoute)")
        val returned = tail.indexOf("return result")
        val release = tail.indexOf("releaseRoute()")
        check(close >= 0 && close < select && select < play && play < returned && returned < release)
        check(android.split("PttCuePolicy.recordEnd(").size == 2)
        check("recordEnd(" !in service && "PttCueKind.RECORD_END" !in service)
    }
    v18("BT route wait runs after successful play before return and cleanup") {
        val tail = android.substringAfter("val result = pcm.finish(").substringBefore("private fun holdRecordEndRoute")
        check("if (PttTones.play(kind, result.diagnostics.actualRoute) > 0L)" in tail)
        val hold = tail.indexOf("holdRecordEndRoute(kind, result.diagnostics.actualRoute)")
        check(hold > tail.indexOf("PttTones.play(kind,") && hold < tail.indexOf("return result"))
        val wait = android.substringAfter("private fun holdRecordEndRoute").substringBefore("private fun bodyInput")
        check("PttCuePolicy.recordEndRouteWaitMs(kind, actualRoute," in wait)
        check("SystemClock.elapsedRealtime() - began, sessionActive(), stop.reason())" in wait)
        check("if (waitMs == 0L) return" in wait && "Thread.sleep(waitMs)" in wait)
    }
    v18("service capture activity and shutdown notification state wiring") {
        check("sessionActive = { !quitting && !destroyed && pttSession.acceptsCapture(id) }" in service)
        val quit = service.substringAfter("if (action in setOf(QUIT, FORGET)) {").substringBefore("if (probeActive")
        check("pttSession.discard(); publishPtt();" in quit)
        val shutdown = service.substringAfter("private suspend fun shutdown(").substringBefore("override fun onDestroy()")
        check("stopForeground(STOP_FOREGROUND_REMOVE)\n        synchronized(notificationLock) { promotedTypes = null }" in shutdown)
    }
    v18("shared actual route usage and complete cue service wiring") {
        check("PttTones.play(PttCueKind.START, diagnostics.actualRoute)" in android)
        check(".setUsage(PttCuePolicy.usage(actualRoute))" in android)
        check("fun play(kind: PttCueKind, actualRoute: PttRoute = PttRoute.BODY)" in android)
        check(service.split("PttTones.play(PttCueKind.COMPLETE)").size == 4)
        check("fun generate(start: Boolean)" !in File("src/gg/neighbor/musedive/core/link/PttSilenceDetector.kt").readText())
    }
    v18("close is idempotent before route cleanup") {
        val events = mutableListOf<Int>()
        val mic = PttCaptureResource<Int>({ events += 1 }, { events += 2 })
        val route = PttRouteLease()
        route.acquire { }; mic.install(0)
        mic.close(); events += 3 // cue starts only after stop/release
        mic.close(); route.release { events += 4 }
        check(events == listOf(1, 2, 3, 4))
    }
    v18("nearby cues own independent static tracks with delayed nonblocking release") {
        val tones = android.substringAfter("object PttTones {").substringBefore("object PttThinkingTone {")
        check("val track = AudioTrack.Builder()" in tones && "var track" !in tones)
        check(".setTransferMode(AudioTrack.MODE_STATIC)" in tones)
        check("val data = PttCuePcm.generate(kind)" in tones)
        check("track.write(data, 0, data.size); track.play()" in tones)
        check("Thread { try { Thread.sleep(PttCaptureTiming.toneLifetime(ms.toLong())) }" in tones)
        check("track.stop()" in tones && "track.release()" in tones && "finally { data.fill(0) }" in tones)
        check(".join(" !in tones)
        for (kind in PttCueKind.entries) check(PttCaptureTiming.toneLifetime(kind.durationMs.toLong()) == kind.durationMs + 350L)
    }
}
private class Time18 : PttWait {
    var ms = 0L
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        repeat(8) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        ms += timeoutMs
        return events.tryReceive().getOrNull()
    }
}
private class Transport18(private val fail: Boolean) : PttTransport {
    private var emit: (PttSignal) -> Unit = {}
    var closed = false
    override suspend fun subscribe(emit: (PttSignal) -> Unit) { this.emit = emit; emit(PttSignal.Opened(200)) }
    override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply {
        if (fail) throw IllegalStateException("CANARY_EXCEPTION_SECRET")
        progress(1, 1, true)
        fun event(text: String) = emit(PttSignal.Event(MuseJson.parse(text.toByteArray()) as JsonObject))
        event("""{"type":"event","event":"agent.status","payload":{"parent_message_id":"CANARY_USER_ID","activity_code":"thinking","activity_text":"CANARY_ACTIVITY_TEXT"}}""")
        event("""{"type":"event","event":"message.assistant","payload":{"id":"CANARY_REPLY_ID","parent_message_id":"CANARY_USER_ID","display_text":"CANARY_PRIVATE_REPLY"}}""")
        event("""{"type":"event","event":"task.status","payload":{"parent_message_id":"CANARY_USER_ID","status":"completed"}}""")
        return HttpReply(200, """{"message_id":"CANARY_USER_ID","session_id":"CANARY_SESSION_ID"}""".toByteArray())
    }
    override fun alive() = true
    override suspend fun close() { closed = true }
}

fun main() = runBlocking {
    val close = "終了（画面を閉じる）"
    val abort = "終了（中止して閉じる）"
    val running = setOf(PttPhase.PREPARING_BT, PttPhase.RECORDING, PttPhase.SUBSCRIBING,
        PttPhase.SENDING, PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING, PttPhase.CANCELLING)
    // Includes legacy WAITING/FINISHED and the internal cancellation transition.
    for (compact in listOf(false, true)) for (auto in listOf(false, true)) for (phase in PttPhase.entries) {
        val u = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT,
            autoMode = auto, compact = compact, pttProbe = PttProbeSnapshot(phase,
                recording = RecordingDiagnostics(actualRoute = PttRoute.BODY))))
        v18("PTT boundary $phase compact=$compact auto=$auto") {
            check(u.endLabel == if (phase in running) abort else close)
            check(u.endEnabled && !u.showExtend && u.surface == Surface.LIGHT)
            check(u.showPttDiscard == (phase == PttPhase.RETRY_PENDING))
            check(u.orbSub.isNotBlank() && u.orbSub != "Direct Talk"); if (phase == PttPhase.RECORDING) check(u.orbSub == "本体")
            check(visible18(u).none { "キャンセル" in it || "Pi Bridge" in it })
            if (phase == PttPhase.PREPARING_BT) check(u.auxText == "準備後に合図します。終了で中止できます")
            if (phase == PttPhase.RECORDING) check(u.auxText == "話し終わると自動で送信します")
        }
    }
    for (mode in UiMode.entries) for (grace in listOf(false, true)) for (compact in listOf(false, true)) {
        // Four quadrants: each has pending OR grace, never both.
        val u = UiState.derive(UiInput(paired = true, mode = mode, autoMode = true,
            autoPending = !grace, autoGrace = grace, compact = compact))
        v18("auto surface and lock $mode grace=$grace compact=$compact") {
            check(u.surface == if (mode == UiMode.PTT) Surface.LIGHT else Surface.AURORA)
            check(u.settingsEnabled && !u.modeSwitchEnabled && !u.autoSwitchEnabled)
            check(u.endLabel == if (grace) "待機へ" else close)
            check(u.orbSub.isNotBlank() && u.orbSub != "Direct Talk" && !u.showPttDiscard && !u.showExtend)
            if (grace) {
                check(u.orbLabel == "待機へ" && u.auxText == "タップで待機へ")
                check(u.capsuleText == if (mode == UiMode.PTT) "自動録音を開始します…" else "自動接続中…")
            }
        }
    }
    for (mode in UiMode.entries) for (paired in listOf(false, true)) for (connected in listOf(false, true))
        for (pairing in listOf(false, true)) v18("idle caption $mode paired=$paired link=$connected pairing=$pairing") {
            val u = UiState.derive(UiInput(mode = mode, paired = paired, linkConnected = connected, pairingActive = pairing))
            check(u.orbSub.isNotBlank() && u.orbSub != "Direct Talk" && u.endLabel == close && !u.showPttDiscard)
            check(visible18(u).none { "キャンセル" in it || "Pi Bridge" in it })
            if (!paired && mode == UiMode.CALL) check("初期設定が必要" in u.capsuleText)
            if (!connected && mode == UiMode.PTT) check(u.capsuleText == "PTT未接続")
        }
    for (auto in listOf(false, true)) for (muted in listOf(false, true)) for (bt in listOf(false, true))
        for (phase in VoicePhase.entries) v18("call regression $phase auto=$auto muted=$muted bt=$bt") {
            val u = UiState.derive(UiInput(paired = true, autoMode = auto,
                voiceActive = phase != VoicePhase.IDLE, snapshot = VoiceSnapshot(phase = phase,
                    muted = muted, routeBluetooth = bt, idleRemainingMs = 60_000)))
            val expected = when {
                phase == VoicePhase.IDLE -> close
                auto -> "通話終了（自動で閉じる）"
                phase == VoicePhase.CONNECTING -> "中止して終了"
                phase == VoicePhase.ENDING -> "終了処理中…"
                else -> "通話終了"
            }
            check(u.endLabel == expected && u.endEnabled == (phase != VoicePhase.ENDING))
            check(!u.showPttDiscard && !u.showExtend)
            check(u.orbSub == if (phase == VoicePhase.IDLE) "タップで開始" else if (bt) "Bluetooth" else "本体")
            check(visible18(u).none { "キャンセル" in it || "Pi Bridge" in it })
            check(u.surface == when {
                phase == VoicePhase.IDLE -> Surface.LIGHT
                muted && phase !in setOf(VoicePhase.CONNECTING, VoicePhase.ENDING) -> Surface.AURORA_MUTED
                else -> Surface.AURORA
            })
        }
    for (auto in listOf(false, true)) for (remaining in listOf(0L, 1L, 10_000L, 10_001L))
        for (overall in listOf(false, true)) v18("call extension boundary auto=$auto remaining=$remaining overall=$overall") {
            val u = UiState.derive(UiInput(autoMode = auto, voiceActive = true,
                snapshot = VoiceSnapshot(phase = VoicePhase.LISTENING, idleRemainingMs = remaining,
                    overallRemainingMs = if (overall) remaining else 1_800_000)))
            val warning = remaining <= 10_000
            check(u.showExtend == (warning && !overall && remaining > 0))
            check(u.endLabel == if (auto) "通話終了（自動で閉じる）" else if (warning) "今すぐ終了" else "通話終了")
            check(u.surface == if (warning) Surface.AURORA_WARN else Surface.AURORA)
        }
    for ((actual, requested, label) in listOf(Triple(PttRoute.BLUETOOTH, PttRoute.BLUETOOTH, "Bluetooth"),
        Triple(PttRoute.BODY, PttRoute.BODY, "本体"), Triple(PttRoute.BODY, PttRoute.BLUETOOTH, "本体（BTからフォールバック）"),
        Triple(PttRoute.UNKNOWN, PttRoute.BLUETOOTH, "録音経路を確認中"))) v18("recording route $actual requested=$requested") {
        val u = UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = PttProbeSnapshot(PttPhase.RECORDING,
            recording = RecordingDiagnostics(actualRoute = actual, requestedRoute = requested))))
        check(u.orbSub == label && u.pttPrimaryAction == PttPrimaryAction.STOP_SEND)
    }
    for (result in PttResult.entries) for (phase in listOf(PttPhase.RETRY_PENDING, PttPhase.COMPLETED))
        v18("result caption and cancellation copy $phase $result") {
            val u = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT,
                pttProbe = PttProbeSnapshot(phase, result = result)))
            check(u.orbSub == if (phase == PttPhase.RETRY_PENDING) "保持中の音声" else "もう一度録音"); check(u.endLabel == close)
            check(visible18(u).none { "キャンセル" in it })
        }
    for (status in listOf(400, 408, 413, 429, 500, 503)) v18("retry discard boundary $status") {
        val u = UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = PttProbeSnapshot(PttPhase.RETRY_PENDING,
            result = PttResult.SEND_REJECTED, diagnostics = PttDiagnostics(ackStatus = status))))
        // Permanent rejection keeps discard on the orb, as in v0.17.
        check(u.showPttDiscard == (status !in listOf(400, 413)))
        check(u.pttPrimaryAction == if (status in listOf(400, 413)) PttPrimaryAction.DISCARD else PttPrimaryAction.RETRY)
    }
    v18("record cancellation result is the sole allowed cancellation copy") {
        val u = UiState.derive(UiInput(mode = UiMode.PTT, paired = true, linkConnected = true,
            pttProbe = PttProbeSnapshot(recording = RecordingDiagnostics(recordOutcome = RecordOutcome.CANCELED))))
        check(u.capsuleText == "キャンセルしました")
        check(visible18(u).filter { "キャンセル" in it } == listOf("キャンセルしました"))
    }
    for (fail in listOf(false, true)) {
        val time = Time18(); val transport = Transport18(fail)
        val output = mutableListOf<String>(); var reply = ""
        val probe = PttProbe(transport, "CANARY_DEVICE_TOKEN", { time.ms }, time, { p ->
            for (mode in UiMode.entries) for (grace in listOf(false, true)) {
                output += visible18(UiState.derive(UiInput(mode = mode, autoGrace = grace, pttProbe = p)))
            }
            output += NotificationUiState.link(p, true, true, time.ms, VoiceSnapshot(), false, "待機").toString()
            output += p.diagnostics.toString()
        }, output::add, { _, text -> reply = text })
        val result = probe.run(PttProtocol.fixedWav())
        v18("real probe canary remains private fail=$fail") {
            check(transport.closed && output.isNotEmpty())
            check((output + result.toString()).none { "CANARY" in it || "session_id" in it || "activity_text" in it })
            if (!fail) check(result.result == PttResult.OK_REPLY && reply == "CANARY_PRIVATE_REPLY")
            else check(reply.isEmpty() && result.result != PttResult.OK_REPLY)
        }
        reply = ""
    }
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val views = File("src/gg/neighbor/musedive/views/CallViews.kt").readText()
    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    v18("discard-only Android controls and settings cancel action") {
        check("pttCancel" !in activity && activity.split("PTT_PROBE_CANCEL").size == 2 && "CANCEL_PTT_RECORDING_AND_OPEN -> action(MuseLinkService.PTT_PROBE_CANCEL)" in activity)
        check("pttControls.visibility = if (state.showPttDiscard) View.VISIBLE else View.INVISIBLE" in activity)
        check("pttControls.addView(pttDiscard" in activity)
        check("showPttCancel" !in File("src/gg/neighbor/musedive/core/ui/UiState.kt").readText())
        check("v0.27より設定遷移時の録音破棄に使う既存の破棄経路" in service && "const val PTT_PROBE_CANCEL" in service)
    }
    v18("single line end button and unchanged layout slots") {
        val end = views.substringAfter("class EndCallButton").substringBefore("class OrbRingView")
        check("maxLines = 1" in end && "ellipsize = TextUtils.TruncateAt.END" in end)
        check("minHeight = UiTokens.dp(context, 56)" in end)
        check("main.item(end, if (compact) dp(CompactMainLayout.END_HEIGHT_DP) else twoLineSlot(14, 24, 56), rowMarginDp)" in activity)
        check("main.item(operationSlot, dp(48))" in activity)
        check("orbSlot.addView(pttControls, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM)" in activity)
        check("marginStart = dp(24); marginEnd = dp(24); bottomMargin = dp(4)" in activity)
        check("auto.gracePending -> cancelGrace(); app.status.voiceActive.value" in activity)
        check("if (mode == UiMode.PTT || app.status.pttProbe.value.active) action(MuseLinkService.QUIT); finish()" in activity)
    }
    v18("all product cancellation copy audited including onboarding") {
        val hits = (File("src").walkTopDown().filter { it.isFile && it.extension == "kt" } +
            File("res").walkTopDown().filter { it.isFile }).flatMap { it.readLines().asSequence() }
            .filter { "キャンセル" in it }.toList()
        check(hits.size == 1 && "RecordOutcome.CANCELED -> \"キャンセルしました\"" in hits.single())
        check("待ち受けを停止" in activity && "待ち受けを停止できます。" in activity)
    }
    v18("app identity notifications and light theme preserved") {
        val manifest = File("AndroidManifest.xml").readText()
        check("android:label=\"Direct Talk for Muse\"" in manifest)
        check("android:theme=\"@android:style/Theme.Material.Light.NoActionBar\"" in manifest)
        check("android:exported=\"false\"" in manifest)
        check("Direct Talk for Muse v\u0024{BuildConfig.VERSION_NAME}" in activity)
        check("Direct Talk diagnostics" in activity)
        check(NotificationUiState.derive(VoiceSnapshot(), false, "待機").title == "Direct Talk for Muse")
        check(NotificationUiState.derive(VoiceSnapshot(phase = VoicePhase.CONNECTING), true, "").title == "Direct Talk 通話中")
        val n = NotificationUiState.link(PttProbeSnapshot(PttPhase.SPEAKING), true, true, 0, VoiceSnapshot(), false, "")
        check(n.title == "Direct Talk PTT" && n.actions == listOf(NotificationAction.PTT_SPEAK_STOP, NotificationAction.QUIT))
    }
    cueChecks18()
    println("v0.18 checks: $count18")
}
