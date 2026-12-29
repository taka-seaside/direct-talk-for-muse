// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.tts.*
import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.JsonObject
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var count20 = 0
private fun v20(name: String, block: () -> Unit) {
    try { block() } catch (e: Throwable) { throw AssertionError("v20 $name", e) }
    count20++; println("PASS v20 $name")
}
private val flags20 = listOf(false, true)
private val warning20 = VoiceSnapshot(phase = VoicePhase.LISTENING, idleRemainingMs = 8_000, audioReady = true)
private fun safe20(n: NotificationUiState) {
    check(listOf(n.title, n.text, n.actions.toString()).none {
        "CANARY" in it || "AA:BB:CC:DD:EE:FF" in it || "session_id" in it || "activity_text" in it
    })
}
private class Time20 : PttWait {
    var ms = 0L
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        repeat(8) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        ms += timeoutMs
        return events.tryReceive().getOrNull()
    }
}
private class Transport20(private val fail: Boolean) : PttTransport {
    private var emit: (PttSignal) -> Unit = {}
    var closed = false
    override suspend fun subscribe(emit: (PttSignal) -> Unit) { this.emit = emit; emit(PttSignal.Opened(200)) }
    override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply {
        if (fail) throw IllegalStateException("CANARY_EXCEPTION_TOKEN_DEVICE_MAC")
        progress(1, 1, true)
        fun event(text: String) = emit(PttSignal.Event(MuseJson.parse(text.toByteArray()) as JsonObject))
        event("""{"type":"event","event":"agent.status","payload":{"parent_message_id":"CANARY_USER_ID","activity_code":"thinking","activity_text":"CANARY_ACTIVITY_TEXT","device_name":"CANARY_DEVICE_NAME","token":"CANARY_TOKEN","mac":"AA:BB:CC:DD:EE:FF"}}""")
        event("""{"type":"event","event":"message.assistant","payload":{"id":"CANARY_REPLY_ID","parent_message_id":"CANARY_USER_ID","display_text":"CANARY_PRIVATE_REPLY"}}""")
        event("""{"type":"event","event":"task.status","payload":{"parent_message_id":"CANARY_USER_ID","status":"completed"}}""")
        return HttpReply(200, """{"message_id":"CANARY_USER_ID","session_id":"CANARY_SESSION_ID","token":"CANARY_TOKEN"}""".toByteArray())
    }
    override fun alive() = true
    override suspend fun close() { closed = true }
}

fun main() = runBlocking {
    // Each cell checks nullable/negative/zero and both warning thresholds, in every UI variant.
    for (phase in VoicePhase.entries) for (active in flags20) for (muted in flags20)
        for (bt in flags20) for (ready in flags20) for (overall in listOf(0L, 5_000L, 8_000L, 1_800_000L))
            v20("UI notification extension parity $phase active=$active muted=$muted bt=$bt ready=$ready overall=$overall") {
                for (idle in listOf(null, -1L, 0L, 1L, 5_000L, 8_000L, 10_000L, 10_001L, 180_000L)) {
                    val s = warning20.copy(phase = phase, idleRemainingMs = idle, overallRemainingMs = overall,
                        muted = muted, routeBluetooth = bt, audioReady = ready)
                    val expected = phase == VoicePhase.LISTENING && idle != null && idle > 0 && idle <= 10_000 && overall > idle
                    val n = NotificationUiState.derive(s, active, "待機")
                    check(s.canExtend == expected && (NotificationAction.EXTEND in n.actions) == expected)
                    for (mode in UiMode.entries) for (compact in flags20) for (auto in flags20) {
                        val ui = UiState.derive(UiInput(paired = true, voiceActive = active, snapshot = s,
                            mode = mode, compact = compact, autoMode = auto))
                        check(ui.showExtend == expected)
                    }
                    check(n.actions.size <= 3)
                    val effective = if (active && phase == VoicePhase.IDLE) VoicePhase.CONNECTING else phase
                    val expectedActions = when (effective) {
                        VoicePhase.IDLE -> listOf(NotificationAction.QUIT)
                        VoicePhase.CONNECTING -> listOf(NotificationAction.CANCEL)
                        VoicePhase.ENDING -> emptyList()
                        else -> (if (expected) listOf(NotificationAction.EXTEND) else emptyList()) +
                            listOf(if (muted) NotificationAction.UNMUTE else NotificationAction.MUTE, NotificationAction.STOP)
                    }
                    check(n.actions == expectedActions)
                    check(n.publicVisibility == (effective != VoicePhase.IDLE))
                }
            }
    for (phase in listOf(VoicePhase.CONNECTING, VoicePhase.ENDING)) v20("warning copied into $phase cannot extend") {
        check(warning20.warning)
        val copied = warning20.copy(phase = phase)
        check(!copied.warning && !copied.canExtend)
        check(NotificationUiState.derive(copied, true, "待機").actions ==
            if (phase == VoicePhase.CONNECTING) listOf(NotificationAction.CANCEL) else emptyList<NotificationAction>())
    }
    v20("muted warning action order") {
        check(NotificationUiState.derive(warning20.copy(muted = true), true, "待機").actions ==
            listOf(NotificationAction.EXTEND, NotificationAction.UNMUTE, NotificationAction.STOP))
    }
    for (active in flags20) for (quitting in flags20) for (destroyed in flags20) for (stopping in flags20)
        v20("extension lifecycle guard active=$active quitting=$quitting destroyed=$destroyed stopping=$stopping") {
            for (s in listOf(null) + VoicePhase.entries.map { warning20.copy(phase = it) } +
                listOf(warning20.copy(idleRemainingMs = 10_001), warning20.copy(idleRemainingMs = null),
                    warning20.copy(idleRemainingMs = 0), warning20.copy(idleRemainingMs = -1),
                    warning20.copy(overallRemainingMs = 8_000))) {
                val expected = active && !quitting && !destroyed && !stopping && s == warning20
                check(VoiceExtendConditions(active, quitting, destroyed, stopping, s).allowed == expected)
            }
        }
    for (muted in flags20) {
        var now = 0L
        val engine = V6Engine()
        val driver = VoiceCallDriver(engine, {}, 180_000, { now }, { 0L })
        val protocol = VoiceProtocol("synthetic-call", { now }, driver)
        driver.initialize(protocol); driver.onEvent(v6event("hatch.voice.session")); driver.prepared(protocol)
        driver.setMuted(muted); now = 172_000
        v20("live driver extension removes warning rejects repeat and retains mute=$muted and overall limit") {
            val before = driver.snapshot()
            check(VoiceExtendConditions(true, false, false, false, before).allowed)
            check(driver.extendIdle())
            val after = driver.snapshot()
            check(after.idleRemainingMs == 38_000L && after.muted == muted)
            check(after.overallRemainingMs == before.overallRemainingMs && !after.canExtend)
            check(!VoiceExtendConditions(true, false, false, false, after).allowed && !driver.extendIdle())
        }
        driver.closeAudio()
    }
    run {
        var now = 0L
        val driver = VoiceCallDriver(V6Engine(), {}, 180_000, { now }, { 0L })
        val protocol = VoiceProtocol("synthetic-call", { now }, driver)
        try {
            driver.initialize(protocol); driver.onEvent(v6event("hatch.voice.session")); driver.prepared(protocol)
            now = 1_625_000
            driver.onEvent(v6event("hatch.voice.session"))
            now = 1_796_000
            v20("live driver overall limit precedes idle warning and disallows extension") {
                val before = driver.snapshot()
                check(before.phase == VoicePhase.LISTENING && before.audioReady && before.warning)
                check(before.idleRemainingMs == 9_000L && before.overallRemainingMs == 4_000L)
                check(before.overallLimited && !before.canExtend)
                check(!VoiceExtendConditions(true, false, false, false, before).allowed)
                check(NotificationAction.EXTEND !in NotificationUiState.derive(before, true, "待機").actions)
            }
        } finally { driver.closeAudio() }
    }

    val publicPtt = setOf(PttPhase.PREPARING_BT, PttPhase.RECORDING, PttPhase.SUBSCRIBING, PttPhase.SENDING,
        PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.CANCELLING, PttPhase.RETRY_PENDING, PttPhase.COMPLETED, PttPhase.SPEAKING)
    for (pttPhase in PttPhase.entries) for (voicePhase in VoicePhase.entries) for (active in flags20)
        v20("public active states and PTT precedence $pttPhase $voicePhase active=$active") {
            val n = NotificationUiState.link(PttProbeSnapshot(pttPhase), true, true, 0,
                warning20.copy(phase = voicePhase), active, "待機 / ペアリング待ち")
            if (pttPhase in publicPtt) {
                check(n.publicVisibility && !n.chronometer && n.title == "Direct Talk PTT")
                check(n.actions == if (pttPhase == PttPhase.SPEAKING)
                    listOf(NotificationAction.PTT_SPEAK_STOP, NotificationAction.QUIT) else listOf(NotificationAction.QUIT))
            } else check(n.publicVisibility == (active || voicePhase != VoicePhase.IDLE))
            check(n.actions.size <= 3)
        }
    // Replay sanitized probe diagnostics through EVERY link phase, result and capsule branch.
    for (fail in flags20) {
        val time = Time20(); val transport = Transport20(fail)
        val snapshots = mutableListOf<PttProbeSnapshot>(); val logs = mutableListOf<String>(); var reply = ""
        val probe = PttProbe(transport, "CANARY_DEVICE_TOKEN", { time.ms }, time,
            { snapshots += it }, logs::add, { _, text -> reply = text })
        val result = probe.run(PttProtocol.fixedWav())
        v20("probe canary source and safe diagnostics fail=$fail") {
            check(transport.closed && snapshots.isNotEmpty())
            check(logs.none { "CANARY" in it })
            if (fail) check(result.result != PttResult.OK_REPLY && reply.isEmpty())
            else check(result.result == PttResult.OK_REPLY && reply == "CANARY_PRIVATE_REPLY")
        }
        for (phase in PttPhase.entries) v20("link all phase canaries fail=$fail phase=$phase") {
            for (seed in snapshots) for (category in listOf(null) + PttResult.entries)
                for (activity in PttActivity.entries) for (paired in flags20) for (connected in flags20) {
                    val p = seed.copy(phase = phase, result = category,
                        diagnostics = seed.diagnostics.copy(activity = activity))
                    val n = NotificationUiState.link(p, paired, connected, time.ms, VoiceSnapshot(), false, "待機 / 未ペアリング")
                    safe20(n)
                    // Active link ignores even an unsafe private standby string.
                    val privateStandby = "Failed (CANARY_REASON) / CANARY_DEVICE_NAME / AA:BB:CC:DD:EE:FF"
                    val poisoned = NotificationUiState.link(p, paired, connected, time.ms, VoiceSnapshot(), false, privateStandby)
                    if (phase in publicPtt) { safe20(poisoned); check(poisoned == n) }
                    else { check(!poisoned.publicVisibility && poisoned.text == privateStandby) }
                }
        }
        reply = ""
    }
    for (phase in PttPhase.entries) v20("PTT remaining capsule branches $phase") {
        for (notice in SpeechNotice.entries) for (availability in TtsAvailability.entries)
            for (outcome in RecordOutcome.entries) for (route in PttRoute.entries) for (duration in listOf(0L, 50_000L, 55_000L)) {
                val p = PttProbeSnapshot(phase, recording = RecordingDiagnostics(recordOutcome = outcome,
                    requestedRoute = route, durationMs = duration), speechNotice = notice,
                    speech = TtsDiagnostics(availability = availability))
                safe20(NotificationUiState.link(p, true, true, 0, VoiceSnapshot(), false, "待機"))
            }
    }
    for (phase in VoicePhase.entries) v20("voice ignores private standby canary $phase") {
        val n = NotificationUiState.derive(warning20.copy(phase = phase), true, "CANARY_REASON")
        safe20(n); check(n.publicVisibility)
    }

    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    val notifications = File("src/gg/neighbor/musedive/cue/Notifications.kt").readText()
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    v20("all PendingIntent request codes unique") {
        val codes = Regex("PendingIntent\\.get(?:Broadcast|Service|Activity)\\(context, (\\d+),")
            .findAll(service + notifications.replace("model.requestCode", pairAgainNotificationModel().requestCode.toString()))
            .map { it.groupValues[1].toInt() }.toList()
        check(codes.sorted() == listOf(1, 2, 3, 4, 5, 10, 11))
    }
    v20("extend explicit immutable updating Broadcast request 5") {
        val pending = service.substringAfter("fun pendingVoiceExtend(").substringBefore("fun refreshTtsAvailability")
        check("PendingIntent.getBroadcast(context, 5," in pending && "getService" !in pending)
        check("Intent(context, NotificationControlReceiver::class.java).setAction(VOICE_EXTEND)" in pending)
        check("PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT" in pending)
    }
    v20("private receiver explicit registration and direct routing") {
        check("registerReceiver(controlReceiver" !in service)
        val receiver = File("src/gg/neighbor/musedive/link/NotificationControlReceiver.kt").readText()
        check("MuseLinkService.notificationControl(intent.action)" in receiver)
        val dispatch = service.substringAfter("fun notificationControl(action: String?)").substringBefore("fun pendingPttSpeakStop")
        check("instance?.takeUnless { it.destroyed || it.quitting } ?: return" in dispatch)
        check("VOICE_EXTEND -> alive.extendVoiceControl()" in dispatch && "startForegroundService" !in dispatch)
        val start = service.substringAfter("fun start(context: Context").substringBefore("// A dynamic")
        check(start.indexOf("instance?.extendVoiceControl(); return true") in 0 until start.indexOf("context.startForegroundService"))
        check("if (action == VOICE_EXTEND)" in start)
    }
    v20("onStartCommand extension returns and stops idle service before FGS") {
        val entry = service.substringAfter("val action = intent?.action ?: START")
        val early = entry.substringBefore("// This action")
        check("if (action == VOICE_EXTEND)" in early && "extendVoiceControl()" in early)
        check("if (!app.status.running.value) stopSelf()" in early && "return START_NOT_STICKY" in early)
        check(entry.indexOf("return START_NOT_STICKY") < entry.indexOf("foreground.refresh()"))
    }
    v20("voice finally blocks extension before cleanup and next accepted start resets stop flag") {
        val startVoice = service.substringAfter("private suspend fun startVoice()").substringBefore("private suspend fun stopVoice(")
        val cleanup = startVoice.substringAfter("} finally {")
        check(cleanup.trimStart().startsWith("callStopRequested = true"))
        check(cleanup.indexOf("callStopRequested = true") < cleanup.indexOf("metrics.cancel()"))
        check(cleanup.indexOf("callStopRequested = true") < cleanup.indexOf("while (!probe.audioClosed)"))
        val accepted = service.substringAfter("if (action == VOICE_TEST) {").substringBefore("} else if (action == PTT_PROBE)")
        check(accepted.indexOf("callStopRequested = false") > accepted.indexOf("if (!foreground.voice(true))"))
        check(accepted.indexOf("callStopRequested = false") in 0 until accepted.indexOf("app.status.voiceActive.value = true"))
        check(Regex("callStopRequested = false").findAll(service).count() == 2) // Initial value and next call.
    }
    v20("live extension pure guard is sole extendIdle call and never changes mute") {
        val control = service.substringAfter("private fun extendVoiceControl()").substringBefore("private var notificationJob")
        check("val probe = voiceProbe ?: return" in control)
        check("VoiceExtendConditions(app.status.voiceActive.value, quitting, destroyed," in control)
        check("callStopRequested, probe.snapshot()).allowed) probe.extendIdle()" in control)
        check("setMuted" !in control && "foreground" !in control && "restartLink" !in control)
        check(Regex("\\.extendIdle\\(").findAll(service).count() == 1)
    }
    v20("notification extend label public field and unmute-only API31 authentication") {
        check("NotificationAction.EXTEND -> \"+30秒 延長\" to MuseLinkService.pendingVoiceExtend(context)" in notifications)
        check("if (model.publicVisibility) builder.setVisibility(Notification.VISIBILITY_PUBLIC)" in notifications)
        check("if (Build.VERSION.SDK_INT >= 31 && action == NotificationAction.UNMUTE)\n                actionBuilder.setAuthenticationRequired(true)" in notifications)
        check(Regex("setAuthenticationRequired").findAll(notifications).count() == 1)
    }
    v20("single extension predicate drives both screen and notification") {
        val ui = File("src/gg/neighbor/musedive/core/ui/UiState.kt").readText()
        check("val canExtend get() = warning && !overallLimited && (idleRemainingMs ?: 0) > 0" in ui)
        check("                s.canExtend," in ui)
        check("if (s.canExtend) NotificationAction.EXTEND" in File("src/gg/neighbor/musedive/core/ui/NotificationUiState.kt").readText())
        check("button(\"+30秒 延長する（待って）\") { action(MuseLinkService.VOICE_EXTEND) }" in activity)
    }
    v20("onboarding retains five steps scrolling and adds single optional cover paragraph") {
        val step = activity.substringAfter("            5 -> {").substringBefore("\n            }")
        check(step.split("body.item(label(").size == 4 && "任意: Galaxy Z Flip" in step && "このアプリ" in step)
        check("Labs" in step && "Good Lock / MultiStar" in step && "Enable Launcher Widget" in step)
        check("Launcherウィジェットを有効化（Enable Launcher Widget）して、Launcherウィジェット（Launcher widget）にこのアプリを選んでください" in step)
        check("body.item(button(\"操作画面へ進む\")" in step)
        check("scrollPage(\"Step ${'$'}step / 5" in activity)
        check("val scroll = ScrollView(this)" in activity.substringAfter("private fun scrollPage").substringBefore("private fun openSettings"))
        check("considerAuto(savedInstanceState == null, false, intent)" in activity)
    }
    v20("manifest main and assist activities no configChanges exact fourteen permissions") {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(File("AndroidManifest.xml"))
        val ns = "http://schemas.android.com/apk/res/android"
        val activities = doc.getElementsByTagName("activity")
        check(activities.length == 2)
        val main = activities.item(0) as org.w3c.dom.Element
        check(main.getAttributeNS(ns, "name") == "gg.neighbor.musedive.MainActivity")
        check(main.getAttributeNS(ns, "resizeableActivity") == "true" && !main.hasAttributeNS(ns, "configChanges"))
        check(doc.getElementsByTagName("uses-permission").length == 14)
        check(doc.documentElement.getAttributeNS(ns, "versionCode") == "44")
        check(doc.documentElement.getAttributeNS(ns, "versionName") == "0.44")
    }
    val manifestDoc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File("AndroidManifest.xml"))
    val androidNs = "http://schemas.android.com/apk/res/android"
    for (attribute in listOf("screenOrientation", "maxAspectRatio", "minAspectRatio"))
        v20("manifest has no $attribute restriction") {
            val elements = manifestDoc.getElementsByTagName("*")
            for (i in 0 until elements.length)
                check(!(elements.item(i) as org.w3c.dom.Element).hasAttributeNS(androidNs, attribute))
        }
    v20("manifest preserves current application label and icon without component overrides") {
        val app = manifestDoc.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        check(app.getAttributeNS(androidNs, "label") == "Direct Talk for Muse")
        check(app.getAttributeNS(androidNs, "icon") == "@mipmap/ic_launcher")
        val elements = manifestDoc.getElementsByTagName("*")
        for (i in 0 until elements.length) {
            val element = elements.item(i) as org.w3c.dom.Element
            if (element !== app) {
                check(!element.hasAttributeNS(androidNs, "label") && !element.hasAttributeNS(androidNs, "icon"))
            }
        }
    }
    v20("manifest has one explicit private notification receiver") {
        val receivers = manifestDoc.getElementsByTagName("receiver")
        check(receivers.length == 1)
        val receiver = receivers.item(0) as org.w3c.dom.Element
        check(receiver.getAttributeNS(androidNs, "name") == "gg.neighbor.musedive.link.NotificationControlReceiver")
        check(receiver.getAttributeNS(androidNs, "exported") == "false" && receiver.getElementsByTagName("intent-filter").length == 0)
    }
    println("V20 checks done: $count20")
}
