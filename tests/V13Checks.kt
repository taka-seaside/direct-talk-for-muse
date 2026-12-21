// SPDX-License-Identifier: Apache-2.0
// v0.13: the auto toggle stays operable during a call so auto-close can be
// turned off before hangup; turning it on in-call never pends a redial.
package directtest

import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.runBlocking

private fun v13State(s: VoiceSnapshot = VoiceSnapshot(), auto: Boolean = false) =
    UiState.derive(UiInput(paired = true, voiceActive = s.phase != VoicePhase.IDLE, snapshot = s, autoMode = auto))
private fun v13Snap(phase: VoicePhase) = VoiceSnapshot(
    phase = phase, idleRemainingMs = 60_000,
    audioReady = phase !in listOf(VoicePhase.IDLE, VoicePhase.CONNECTING))
private fun v13Eligible() = AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false)
private fun v13Restored(a: AutoCallController) =
    AutoCallController(a.consumed, a.autoOrigin, a.hadAudioReady, a.previousPhase, a.finishConsumed)

fun main() = runBlocking {
    for (phase in listOf(VoicePhase.CONNECTING, VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)) {
        test("v13 auto toggle operable during $phase while mode stays locked and settings ends the call") {
            val u = v13State(v13Snap(phase), auto = true)
            check(u.autoSwitchEnabled && !u.modeSwitchEnabled && u.settingsEnabled && !u.modeSwitchVisible)
        }
    }
    test("v13 auto toggle locked during ending grace and pairing") {
        check(!v13State(v13Snap(VoicePhase.ENDING), auto = true).autoSwitchEnabled)
        check(!UiState.derive(UiInput(paired = true, autoMode = true, autoGrace = true)).autoSwitchEnabled)
        check(!UiState.derive(UiInput(paired = true, pairingActive = true)).autoSwitchEnabled)
    }
    for (mode in UiMode.entries) {
        test("v13 standby $mode keeps auto and mode switches operable") {
            val u = UiState.derive(UiInput(paired = true, mode = mode))
            check(u.autoSwitchEnabled && u.modeSwitchEnabled && u.settingsEnabled)
        }
    }
    test("v13 active flag bridging idle snapshot still allows auto toggle") {
        val u = UiState.derive(UiInput(paired = true, voiceActive = true, autoMode = true))
        check(u.capsuleText.startsWith("接続中 1/4") && u.autoSwitchEnabled && !u.modeSwitchEnabled)
    }
    test("v13 in-call hint and end label follow the toggle") {
        val on = v13State(v13Snap(VoicePhase.LISTENING), auto = true)
        val off = v13State(v13Snap(VoicePhase.LISTENING), auto = false)
        check(on.autoHintText == "終話後に自動で閉じる（設定を開くと終了して閉じない）" && on.endLabel == "通話終了（自動で閉じる）")
        check(off.autoHintText == "設定を開くと通話を終了します" && off.endLabel == "通話終了")
    }
    test("v13 ending and standby hints are explicit") {
        check(v13State(v13Snap(VoicePhase.ENDING), auto = true).autoHintText == "終了処理中…")
        check(v13State(auto = true).autoHintText == "起動で即通話 → 終話後に自動で閉じる")
        check(v13State(auto = false).autoHintText == "手動開始 → 終了後も待機画面を維持")
    }
    test("v13 switch-on in call clears pending and closes without redial") {
        val a = AutoCallController()
        a.launch(true, false, false, v13Eligible().copy(active = true, phase = VoicePhase.ENDING), 0)
        check(a.pending)
        a.observe(v13Snap(VoicePhase.LISTENING), true, true)
        check(!a.toggleOn(v13Eligible().copy(active = true, phase = VoicePhase.LISTENING), 100, inCall = true))
        check(!a.pending && !a.gracePending && a.lastReason == "switch-on-in-call")
        a.observe(v13Snap(VoicePhase.ENDING), true, true)
        check(a.observe(VoiceSnapshot(), true, true))
        check(!a.retry(v13Eligible(), 200) && !a.takeStart(v13Eligible(), 2000))
    }
    test("v13 switch-on in call defensively clears deferred grace") {
        val a = AutoCallController()
        check(a.launch(true, false, false, v13Eligible(), 0))
        a.deferGrace(100)
        check(!a.toggleOn(v13Eligible().copy(active = true, phase = VoicePhase.CONNECTING), 200, inCall = true))
        check(!a.gracePending && !a.graceDeferred && !a.pending && a.lastReason == "switch-on-in-call")
    }
    test("v13 switch-off in call stays on standby and never replays finish") {
        val a = AutoCallController()
        a.launch(true, false, false, v13Eligible().copy(active = true, phase = VoicePhase.ENDING), 0)
        check(a.pending)
        a.observe(v13Snap(VoicePhase.LISTENING), true, true)
        a.cancelGrace("switch-off")
        check(!a.pending && !a.gracePending)
        a.observe(v13Snap(VoicePhase.ENDING), false, true)
        check(!a.observe(VoiceSnapshot(), false, true))
        check(!a.observe(VoiceSnapshot(), true, true))
    }
    for (auto in listOf(false, true)) {
        test("v13 connecting failure never finishes with auto=$auto") {
            val a = AutoCallController()
            a.observe(v13Snap(VoicePhase.CONNECTING), auto, true)
            a.observe(v13Snap(VoicePhase.ENDING).copy(audioReady = false), auto, true)
            check(!a.observe(VoiceSnapshot(), auto, true))
        }
    }
    test("v13 connecting switch-off then established call stays open") {
        val a = AutoCallController()
        a.observe(v13Snap(VoicePhase.CONNECTING), true, true)
        a.cancelGrace("switch-off")
        a.observe(v13Snap(VoicePhase.LISTENING), false, true)
        a.observe(v13Snap(VoicePhase.ENDING), false, true)
        check(!a.observe(VoiceSnapshot(), false, true))
    }
    test("v13 connecting switch-on then established call closes once") {
        val a = AutoCallController()
        a.observe(v13Snap(VoicePhase.CONNECTING), false, true)
        check(!a.toggleOn(v13Eligible().copy(active = true, phase = VoicePhase.CONNECTING), 0, inCall = true))
        check(!a.pending && !a.gracePending)
        a.observe(v13Snap(VoicePhase.LISTENING), true, true)
        a.observe(v13Snap(VoicePhase.ENDING), true, true)
        check(a.observe(VoiceSnapshot(), true, true) && !a.observe(VoiceSnapshot(), true, true))
    }
    for (auto in listOf(false, true)) {
        test("v13 recreation preserves in-call toggle outcome auto=$auto") {
            var a = AutoCallController()
            a.observe(v13Snap(VoicePhase.LISTENING), auto, true)
            if (auto) a.toggleOn(v13Eligible().copy(active = true, phase = VoicePhase.LISTENING), 0, inCall = true)
            else a.cancelGrace("switch-off")
            a.observe(v13Snap(VoicePhase.ENDING), auto, true)
            a = v13Restored(a)
            check(a.observe(VoiceSnapshot(), auto, true) == auto)
        }
    }
    test("v13 standby switch-on still schedules grace") {
        val a = AutoCallController()
        check(a.toggleOn(v13Eligible(), 0) && a.gracePending && a.lastReason == "grace-toggle")
        check(a.takeStart(v13Eligible(), 1500))
    }
    test("v13 meta names the silence countdown and drops duplicated elapsed") {
        val u = v13State(v13Snap(VoicePhase.LISTENING).copy(
            elapsedMs = 23_000, idleRemainingMs = 90_000, routeBluetooth = true))
        check(u.capsuleText == "通話中 00:23 ・ 聞き取り中")
        check(u.metaText == "Bluetooth ・ 無言自動終話まで あと1:30")
    }
    test("v13 meta names the overall limit when it is the binding countdown") {
        val u = v13State(v13Snap(VoicePhase.LISTENING).copy(
            elapsedMs = 23_000, idleRemainingMs = 90_000, overallRemainingMs = 45_000, routeBluetooth = true))
        check(u.metaText == "Bluetooth ・ 通話上限まで あと0:45")
    }
    test("v13 muted capsule keeps elapsed once and meta keeps the countdown") {
        val u = v13State(v13Snap(VoicePhase.LISTENING).copy(
            elapsedMs = 23_000, idleRemainingMs = 90_000, muted = true, routeBluetooth = true))
        check(u.capsuleText == "ミュート中 00:23 ・ 聞き取り停止中")
        check(u.metaText == "Bluetooth ・ 無言自動終話まで あと1:30")
    }
    test("v13 cover-sized window uses compact main layout") {
        check(isCompactMainLayout(361, 399))
        check(isCompactMainLayout(411, 411))
    }
    test("v13 main portrait window keeps full layout") {
        check(!isCompactMainLayout(411, 960))
        check(!isCompactMainLayout(411, 0))
    }
    println("V13 checks done")
}
