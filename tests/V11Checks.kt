// SPDX-License-Identifier: Apache-2.0
// Pure UI models and the real call driver with synthetic audio and an injected clock.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.AppStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import java.util.concurrent.CopyOnWriteArrayList

private fun state(s: VoiceSnapshot = VoiceSnapshot(), auto: Boolean = false) =
    UiState.derive(UiInput(paired = true, voiceActive = s.phase != VoicePhase.IDLE, snapshot = s, autoMode = auto))
private fun snap(phase: VoicePhase = VoicePhase.LISTENING, remaining: Long? = 60_000, muted: Boolean = false) =
    VoiceSnapshot(phase = phase, idleRemainingMs = remaining, muted = muted, audioReady = phase !in listOf(VoicePhase.IDLE, VoicePhase.CONNECTING))
private fun eligible() = AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false)
private fun restored(a: AutoCallController) = AutoCallController(a.consumed, a.autoOrigin, a.hadAudioReady, a.previousPhase, a.finishConsumed)
private class UiDriver(val limit: Long = 180_000) {
    var now = 0L
    val engine = V6Engine()
    val events = CopyOnWriteArrayList<String>()
    val transitions = CopyOnWriteArrayList<VoiceSnapshot>()
    val driver = VoiceCallDriver(engine, events::add, limit, { now }, { 0L }, onSnapshot = transitions::add)
    private val protocol = VoiceProtocol("synthetic-call", { now }, driver)
    suspend fun ready() { driver.initialize(protocol); driver.onEvent(v6event("hatch.voice.session")); driver.prepared(protocol) }
    fun count() = driver.stats().split(' ').single { it.startsWith("idleExtend=") }.substringAfter('=').toLong()
}

fun main() = runBlocking {
    test("v11 initial mode CALL starts without normal link connectivity") {
        val i = UiInput(paired = true)
        check(i.mode == UiMode.CALL && !i.linkConnected)
        val u = UiState.derive(i)
        check(u.surface == Surface.LIGHT && u.orbLabel == "通話開始" && u.orbEnabled)
        check(u.capsuleText == "通話待機 ・ 接続準備OK" && u.endLabel == "終了（画面を閉じる）")
        check(state(auto = true).endLabel == "終了（画面を閉じる）")
        check(u.settingsEnabled && u.autoSwitchEnabled && u.modeSwitchEnabled && u.modeSwitchVisible && u.ringStyle == RingStyle.NONE)
    }
    test("v11 PTT without normal link remains disabled (v14 reason)") {
        val u = UiState.derive(UiInput(paired = true, mode = UiMode.PTT))
        check(!u.orbEnabled && u.auxText == "通常link未接続のため実行できません" && u.surface == Surface.LIGHT)
    }
    test("v11 unpaired and pairing lock call start") {
        check(!UiState.derive(UiInput()).orbEnabled)
        val u = UiState.derive(UiInput(paired = true, pairingActive = true))
        check(!u.orbEnabled && !u.settingsEnabled && !u.autoSwitchEnabled)
    }
    for ((step, text) in listOf("接続先確認", "暗号化確立", "セッション開始", "音声経路準備").withIndex()) {
        test("v11 connecting ${step + 1}/4 ignores muted overlay and permits cancel") {
            val u = state(snap(VoicePhase.CONNECTING, muted = true).copy(connectStep = step + 1))
            check(u.capsuleText == "接続中 ${step + 1}/4 ・ $text")
            check(u.surface == Surface.AURORA && !u.orbEnabled && u.endEnabled && u.endLabel == "中止して終了")
            check(u.ringStyle == RingStyle.ARC && u.ringProgress == (step + 1) / 4f)
            check(u.settingsEnabled && u.autoSwitchEnabled && !u.modeSwitchEnabled && !u.modeSwitchVisible && !u.showExtend)
        }
    }
    test("v11 active flag bridges the snapshot before driver construction") {
        val u = UiState.derive(UiInput(paired = true, voiceActive = true))
        check(!u.orbEnabled && u.settingsEnabled && u.capsuleText.startsWith("接続中 1/4"))
    }
    for (phase in listOf(VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)) {
        for (muted in listOf(false, true)) {
            test("v11 $phase with muted=$muted derives independent controls") {
                val u = state(snap(phase, if (phase == VoicePhase.THINKING) null else 165_000, muted).copy(elapsedMs = 192_999))
                check(u.orbEnabled && u.orbLabel == if (muted) "ミュート解除" else "ミュートする")
                check(u.surface == if (muted) Surface.AURORA_MUTED else Surface.AURORA)
                check(!u.showExtend && u.settingsEnabled && u.autoSwitchEnabled && !u.modeSwitchEnabled && !u.modeSwitchVisible)
                check(u.endEnabled && u.endLabel == "通話終了" && u.capsuleText.contains("03:12") && !u.metaText.contains("03:12"))
                when (phase) {
                    VoicePhase.THINKING -> { check(!u.metaText.contains("あと")); check(u.capsuleText.contains("考えています")); check(u.breathing == !muted); if (!muted) check(u.auxText == "発話できます（マイク開放中）" && u.ringStyle == RingStyle.DASHED_SPIN) }
                    VoicePhase.SPEAKING -> check(u.auxText == if (muted) "ミュート解除で割り込めます" else "喋ると割り込めます")
                    else -> check(u.metaText.contains("無言自動終話まで あと2:45") && u.ringProgress == 165_000 / 180_000f)
                }
            }
        }
    }
    for (muted in listOf(false, true)) {
        test("v11 warning dominates mute surface but retains unmute muted=$muted") {
            val u = state(snap(remaining = 8_000, muted = muted))
            check(u.surface == Surface.AURORA_WARN && u.showExtend && u.endLabel == "今すぐ終了")
            check(u.capsuleText == (if (muted) "ミュート中・" else "") + "あと8秒で終了します")
            check(u.orbLabel == if (muted) "ミュート解除" else "ミュートする")
            check(state(snap(remaining = 8_000, muted = muted), auto = true).endLabel == "通話終了（自動で閉じる）")
        }
        test("v11 overall deadline warning cannot offer idle extension muted=$muted") {
            val u = state(snap(remaining = 80_000, muted = muted).copy(overallRemainingMs = 500))
            check(u.surface == Surface.AURORA_WARN && !u.showExtend && u.auxText == "まもなく上限で終了します")
        }
    }
    for (phase in listOf(VoicePhase.CONNECTING, VoicePhase.THINKING, VoicePhase.SPEAKING, VoicePhase.ENDING)) {
        test("v11 no warning or extension during $phase even with near deadline") {
            val u = state(snap(phase, 1, true).copy(overallRemainingMs = 1))
            check(u.surface != Surface.AURORA_WARN && !u.showExtend)
            if (phase == VoicePhase.ENDING) check(!u.orbEnabled && !u.endEnabled && !u.settingsEnabled && u.surface == Surface.AURORA)
        }
    }
    test("v11 equal overall and idle limits suppress extension") {
        check(!state(snap(remaining = 8_000).copy(overallRemainingMs = 8_000)).showExtend)
    }
    test("v11 expiry at zero offers no stale extension") { check(!state(snap(remaining = 0)).showExtend) }
    for ((ms, text) in listOf(61_000L to "あと1:01", 60_000L to "あと1:00", 11_000L to "あと0:11", 10_001L to "あと0:11", 10_000L to "あと10秒", 500L to "あと1秒", 0L to "あと0秒", -1L to "あと0秒")) {
        test("v11 remaining ceil boundary $ms") { check(remainingText(ms) == text); check(state(snap(remaining = ms)).showExtend == (ms in 1..10_000)) }
    }
    test("v11 elapsed floor and long duration") {
        check(elapsedText(999) == "00:00" && elapsedText(1000) == "00:01" && elapsedText(299_999) == "04:59")
    }
    for (phase in VoicePhase.entries.filter { it != VoicePhase.IDLE }) {
        test("v11 auto ON unified end label $phase") { check(state(snap(phase), true).endLabel == "通話終了（自動で閉じる）") }
    }
    test("v11 auto grace has an immediate escape with fixed control slots") {
        val u = UiState.derive(UiInput(paired = true, autoMode = true, autoGrace = true))
        check(u.capsuleText == "自動接続中…" && u.auxText == "タップで待機へ" && u.orbEnabled && u.orbLabel == "待機へ" && u.endLabel == "待機へ")
        check(u.endEnabled && u.settingsEnabled && !u.autoSwitchEnabled && !u.modeSwitchEnabled)
    }
    for (phase in VoicePhase.entries) {
        test("v11 notification actions $phase") {
            val n = NotificationUiState.derive(snap(phase), phase != VoicePhase.IDLE, "待機")
            check(n.actions == when (phase) { VoicePhase.IDLE -> listOf(NotificationAction.QUIT); VoicePhase.CONNECTING -> listOf(NotificationAction.CANCEL); VoicePhase.ENDING -> emptyList(); else -> listOf(NotificationAction.MUTE, NotificationAction.STOP) })
            check(n.chronometer == (phase != VoicePhase.IDLE))
            check(n.title == if (phase == VoicePhase.IDLE) "Direct Talk for Muse" else "Direct Talk 通話中")
        }
    }
    for ((ms, text) in listOf(180_000L to "あと3分", 60_001L to "あと2分", 60_000L to "あと1分", 59_999L to "あと60秒", 50_001L to "あと60秒", 50_000L to "あと50秒", 10_001L to "あと20秒", 10_000L to "あと10秒で終了します", 500L to "あと1秒で終了します")) {
        test("v11 notification remaining buckets $ms") {
            val n = NotificationUiState.derive(snap(remaining = ms), true, "待機")
            check(n.text.contains(text))
        }
    }
    test("v11 notification is stable within timer bucket and independent of elapsed") {
        val a = snap(remaining = 50_000)
        check(NotificationUiState.derive(a, true, "待機") == NotificationUiState.derive(a.copy(elapsedMs = 500, idleRemainingMs = 49_500), true, "待機"))
    }
    test("v11 notification mute warning retains unmute and route") {
        val n = NotificationUiState.derive(snap(remaining = 8_000, muted = true).copy(routeBluetooth = true), true, "待機")
        check(n.text == "ミュート中・あと8秒で終了します ・ Bluetooth" && n.actions == listOf(NotificationAction.EXTEND, NotificationAction.UNMUTE, NotificationAction.STOP))
    }
    test("v11 notification active-turn has no idle remaining and active bridges initial snapshot") {
        check(!NotificationUiState.derive(snap(VoicePhase.THINKING, null), true, "待機").text.contains("あと"))
        check(NotificationUiState.derive(VoiceSnapshot(), true, "待機").actions == listOf(NotificationAction.CANCEL))
    }
    for ((name, valid) in listOf("MuseGadget-FLIP-ABCDEF" to true, "MuseGadget-TEST1-123456" to true, "MG-FLIP-ABCDEF" to false, "MuseGadget-FLIP-ABCDE" to false, "MuseGadget-FLIP-ABCDEFG" to false, "MuseGadget-flip-ABCDEF" to false, "MuseGadget-FLIP-ABCDEF " to false)) {
        test("v11 device name validation case $name") { check(OnboardingValidator.deviceName(name) == valid) }
    }
    // Labels deliberately omit even synthetic token values from test output.
    for ((index, pair) in listOf("mgst_abcdefg" to true, "mgst_abcdef" to false, "other_abcdefg" to false, "mgst_abc defg" to false, "mgst_abcdefg\n" to false, "mgst_abc\u0000defg" to false).withIndex()) {
        test("v11 token validation synthetic case $index") { check(OnboardingValidator.token(pair.first).valid == pair.second) }
    }
    for (mask in 0..15) {
        test("v11 permission remaining mask=$mask") {
            check(OnboardingValidator.permissionsRemaining(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0) == 4 - Integer.bitCount(mask))
        }
    }
    test("v11 notification permission before API33 is already allowed") {
        check(OnboardingValidator.notificationsGranted(26, false) && OnboardingValidator.notificationsGranted(32, false))
        check(!OnboardingValidator.notificationsGranted(33, false) && OnboardingValidator.notificationsGranted(35, true))
    }
    test("v11 auto grace starts only after 1500ms and once per launch") {
        val a = AutoCallController(); val c = eligible()
        check(a.launch(true, false, false, c, 0) && a.gracePending)
        check(!a.takeStart(c, 1499) && a.takeStart(c, 1500) && !a.takeStart(c, 1501))
        check(a.autoOrigin && !a.launch(true, false, false, c, 2000))
    }
    test("v11 second launcher activation in same process starts again") {
        val a = AutoCallController(); val c = eligible()
        a.launch(true, false, false, c, 0); a.cancelGrace()
        check(a.launch(false, true, false, c, 2000) && a.takeStart(c, 3500))
    }
    test("v11 recreation never schedules or resumes grace") {
        val a = AutoCallController(); val c = eligible(); a.launch(true, false, false, c, 0)
        val b = restored(a)
        check(!b.gracePending && !b.launch(false, false, false, c, 500) && !b.takeStart(c, 2000))
    }
    test("v11 notification fresh or singleTop activation cannot auto dial") {
        val a = AutoCallController(); val c = eligible()
        check(!a.launch(true, false, true, c, 0) && !a.takeStart(c, 2000))
        check(!a.launch(false, false, true, c, 2000))
    }
    test("v11 notification arriving during grace cancels pending auto dial") {
        val a = AutoCallController(); val c = eligible(); a.launch(true, false, false, c, 0)
        check(!a.launch(false, false, true, c, 1000) && !a.gracePending && !a.takeStart(c, 2000))
    }
    for (reason in listOf("off", "unpaired", "permission", "active", "ending", "pairing", "settings")) {
        test("v11 auto start rejected when $reason") {
            val c = when (reason) { "off" -> eligible().copy(auto = false); "unpaired" -> eligible().copy(paired = false); "permission" -> eligible().copy(permissions = false); "active" -> eligible().copy(active = true); "ending" -> eligible().copy(phase = VoicePhase.ENDING); "pairing" -> eligible().copy(pairing = true); else -> eligible().copy(main = false) }
            val a = AutoCallController(); check(!a.launch(true, false, false, c, 0) && !a.gracePending)
        }
    }
    test("v11 grace cancellation returns to unlocked standby") {
        val a = AutoCallController(); val c = eligible(); a.launch(true, false, false, c, 0); a.cancelGrace()
        check(!a.takeStart(c, 2000) && !a.autoOrigin && state().autoSwitchEnabled && state().settingsEnabled)
    }
    test("v11 changed prerequisites during grace suppress start") {
        val a = AutoCallController(); val c = eligible(); a.launch(true, false, false, c, 0)
        check(!a.takeStart(c.copy(permissions = false), 1500) && !a.gracePending)
    }
    for (failure in listOf("rejected", "connect-cancel", "connect-failed")) {
        test("v11 auto $failure never closes Activity") {
            val a = AutoCallController(); val c = eligible(); a.launch(true, false, false, c, 0); a.takeStart(c, 1500)
            if (failure == "rejected") a.startFailed() else {
                a.observe(snap(VoicePhase.CONNECTING), true, true)
                a.observe(snap(VoicePhase.ENDING).copy(audioReady = false), true, true)
            }
            check(!a.observe(VoiceSnapshot(), true, true))
        }
    }
    test("v11 established call closes once after ENDING then idle including recreation") {
        var a = AutoCallController()
        a.observe(snap(), true, true); a.observe(snap(VoicePhase.ENDING), true, true); a = restored(a)
        check(a.observe(VoiceSnapshot(), true, true) && !a.observe(VoiceSnapshot(), true, true))
    }
    for (guard in listOf("settings", "auto-off", "pending-redial")) {
        test("v11 auto finish suppressed by $guard and never replays later") {
            val a = AutoCallController(); a.observe(snap(), true, true); a.observe(snap(VoicePhase.ENDING), true, true)
            check(!a.observe(VoiceSnapshot(), guard != "auto-off", guard != "settings", guard == "pending-redial"))
            check(!a.observe(VoiceSnapshot(), true, true))
        }
    }
    test("v11 new Activity opened after notification ending never closes on stale idle") {
        val a = AutoCallController(); check(!a.observe(VoiceSnapshot(), true, true))
        check(!a.observe(VoiceSnapshot(), true, true))
    }
    test("v11 AppStatus retains rapid ENDING to IDLE for a delayed lifecycle consumer") {
        val status = AppStatus()
        val observed = mutableListOf<VoiceSnapshot>()
        val collect = launch(start = CoroutineStart.UNDISPATCHED) { status.voiceSnapshotEvents.take(3).toList(observed) }
        status.updateVoiceSnapshot(snap())
        status.updateVoiceSnapshot(snap(VoicePhase.ENDING))
        status.updateVoiceSnapshot(VoiceSnapshot())
        collect.join()
        check(observed.map { it.phase } == listOf(VoicePhase.LISTENING, VoicePhase.ENDING, VoicePhase.IDLE))
        val a = AutoCallController()
        check(observed.map { a.observe(it, true, true) } == listOf(false, false, true))
        val reopened = status.voiceSnapshotEvents.take(1).toList().single()
        check(reopened.phase == VoicePhase.IDLE && !AutoCallController().observe(reopened, true, true))
    }
    for (remaining in listOf(30_001L, 30_000L, 10_000L, 1L, 0L)) {
        test("v11 real driver extension boundary remaining=$remaining") {
            val h = UiDriver(); h.ready(); h.now = h.limit - remaining
            val before = h.driver.snapshot(); val eventCount = h.events.size
            val allowed = remaining in 1..30_000
            check(h.driver.extendIdle() == allowed && h.count() == if (allowed) 1L else 0L)
            check(h.driver.snapshot().idleRemainingMs == if (allowed) remaining + 30_000 else before.idleRemainingMs)
            check(h.driver.snapshot().overallRemainingMs == before.overallRemainingMs)
            if (allowed) {
                check(h.events.last().contains("beforeMs=$remaining remainingMs=${remaining + 30_000} muted=0"))
                check(!h.driver.extendIdle() && h.count() == 1L)
            } else check(h.events.size == eventCount)
            h.driver.closeAudio()
        }
    }
    test("v11 extension clamps activity to now and never exceeds short configured idle") {
        val h = UiDriver(20_000); h.ready(); h.now = 15_000
        check(h.driver.extendIdle() && h.driver.snapshot().idleRemainingMs == 20_000L)
        check(h.count() == 1L); h.driver.closeAudio()
    }
    for (phase in listOf("connecting", "ending", "stop", "remote", "closing", "thinking", "speaking")) {
        test("v11 real driver extension refuses $phase without log or counter") {
            val h = UiDriver(); if (phase != "connecting") h.ready()
            when (phase) {
                "ending" -> h.driver.beginEnding(false).await()
                "stop" -> h.driver.stop()
                "remote" -> h.driver.remoteStop()
                "closing" -> h.driver.closeAudio()
                "thinking" -> h.driver.onEvent(v6turn())
                "speaking" -> h.engine.queued = 40
            }
            h.now = 175_000
            val extensions = h.events.filter { it.startsWith("Voice idle: extend=") }
            check(!h.driver.extendIdle() && h.count() == 0L && h.events.filter { it.startsWith("Voice idle: extend=") } == extensions)
            h.driver.closeAudio()
        }
    }
    test("v11 extension works muted and immediately publishes remaining") {
        val h = UiDriver(); h.ready(); h.driver.setMuted(true); h.now = 175_000
        check(h.driver.extendIdle() && h.driver.snapshot().muted && h.transitions.last().idleRemainingMs == 35_000L)
        check(h.events.last().endsWith("muted=1")); h.driver.closeAudio()
    }
    test("v11 driver publishes semantic snapshots at each transition with no secret fields") {
        val h = UiDriver(); h.driver.connectingStep(2); check(h.transitions.last().connectStep == 2)
        h.ready(); check(h.transitions.last().audioReady && h.transitions.last().phase == VoicePhase.LISTENING)
        h.driver.onEvent(v6turn()); check(h.transitions.last().phase == VoicePhase.THINKING && h.transitions.last().idleRemainingMs == null)
        h.driver.setMuted(true); check(h.transitions.last().muted)
        h.engine.bluetooth = true; h.engine.capture(ByteArray(1920), false); check(h.transitions.last().routeBluetooth)
        h.driver.stop(); check(h.transitions.last().phase == VoicePhase.ENDING)
        val text = h.transitions.joinToString(); check(!text.contains("private-") && !text.contains("synthetic-call"))
        h.driver.closeAudio()
    }
    test("v11 actual session extend delays idle exactly 30 seconds and keeps final cleanup") {
        virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
            clock.advanceBy(175_000); check(f.call.extendIdle())
            clock.advanceBy(5_000); check(!result.isCompleted)
            clock.advanceBy(29_999); check(!result.isCompleted)
            clock.advanceBy(1); check(result.await().reason == "IDLE_TIMEOUT" && f.engine.endCues == 1)
        }
    }
    test("v11 actual call overall limit remains absolute after extension") {
        virtualCall(idleMs = 180_000, bodyMs = 180_000) { f, clock, result ->
            clock.advanceBy(175_000)
            check(!state(f.call.snapshot()).showExtend)
            f.call.extendIdle(); clock.advanceBy(5_000)
            check(result.await().reason == "OVERALL_TIMEOUT")
        }
    }
    println("PASS: v0.11 UI and lifecycle checks complete; synthetic data only.")
}
