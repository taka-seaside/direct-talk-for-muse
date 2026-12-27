// SPDX-License-Identifier: Apache-2.0
// v0.36: screen-off explicit mode switch. The set_mode command proceeds
// in both directions with the screen off; ordinary auto-start keeps its
// resumed gate. Mic FGS type is retained across the transition.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count36 = 0
private fun check36(name: String, block: () -> Unit) { block(); count36++; println("PASS v36 $name") }
private fun expect36(value: Boolean) { if (!value) error("expectation failed") }

private fun state36(targetCall: Boolean, resumed: Boolean, voiceActive: Boolean = false,
    phase: VoicePhase = VoicePhase.IDLE, audioClosed: Boolean = true, pttActive: Boolean = false) =
    ModeSwitchState(if (targetCall) UiMode.PTT else UiMode.CALL, voiceActive, phase, audioClosed,
        pttActive, true, true, false, resumed, autoEnabled = true, endedCallForSwitch = true)
private fun cond36(coolingDown: Boolean = false) =
    AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false, coolingDown = coolingDown)

fun main() {
    check36("ptt to call starts screen off") {
        expect36(decideModeSwitch(PendingModeSwitch(UiMode.CALL, 0, 1),
            state36(true, resumed = false), 2000) == ModeSwitchAction.START_CALL)
    }
    check36("ptt to call still waits for ptt turn screen off") {
        expect36(decideModeSwitch(PendingModeSwitch(UiMode.CALL, 0, 1),
            state36(true, resumed = false, pttActive = true), 1000) == ModeSwitchAction.WAIT)
    }
    check36("call to ptt ends then records screen off") {
        expect36(decideModeSwitch(PendingModeSwitch(UiMode.PTT, 0, 1),
            state36(false, resumed = false, voiceActive = true, phase = VoicePhase.SPEAKING, audioClosed = false), 0) ==
            ModeSwitchAction.END_CALL)
        expect36(decideModeSwitch(PendingModeSwitch(UiMode.PTT, 0, 1),
            state36(false, resumed = false), 2000) == ModeSwitchAction.APPLY_PTT_AND_RECORD)
    }
    check36("mode switch grace origin survives pause defer") {
        val c = AutoCallController()
        expect36(c.queueModeSwitchPtt(cond36(), 0))
        expect36(c.modeSwitchOrigin)
        c.deferGrace(100)
        expect36(!c.graceDeferred)
        expect36(c.takeStart(cond36(), 1500))
        expect36(!c.modeSwitchOrigin)
    }
    check36("mode switch pending keeps origin through cooldown retry") {
        val c = AutoCallController()
        expect36(!c.queueModeSwitchPtt(cond36(coolingDown = true), 0))
        expect36(c.pending && c.modeSwitchOrigin)
        expect36(c.retry(cond36(), 5000) && c.gracePending && c.modeSwitchOrigin)
    }
    check36("ordinary auto start has no mode switch origin") {
        val c = AutoCallController()
        expect36(c.launch(true, false, false, cond36(), 0))
        expect36(!c.modeSwitchOrigin)
        c.deferGrace(100)
        expect36(c.graceDeferred)
    }
    check36("cancel clears origin") {
        val c = AutoCallController()
        c.queueModeSwitchPtt(cond36(), 0)
        c.cancelGrace("user")
        expect36(!c.modeSwitchOrigin && !c.gracePending)
    }
    check36("service gates bypass only for explicit command") {
        val s = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        expect36("(app.activityVisible || modeSwitch || assistTrigger)" in s)
        expect36("app.activityVisible || modeSwitch || assistTrigger," in s)
        expect36("putExtra(\"modeSwitch\", modeSwitch)" in s)
    }
    check36("mic fgs retained across transition and released terminal") {
        val s = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        expect36("mic-retained reason=mode-switch-ptt" in s)
        expect36("mic-released reason=ptt-terminal" in s)
        expect36("retainMicForModeSwitchInternal" in s)
    }
    check36("activity wires explicit gate and screen label") {
        val a = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect36("beginVoice(modeSwitch = true)" in a)
        expect36("beginAutomaticPtt(modeSwitch = origin, assist = assist)" in a)
        expect36("\"explicit-command\"" in a)
        expect36("auto.modeSwitchOrigin" in a)
    }
    check36("manifest version 39 permissions 14") {
        val m = File("AndroidManifest.xml").readText()
        expect36("versionCode=\"43\"" in m && "versionName=\"0.43\"" in m)
        expect36(m.split("uses-permission").size - 1 == 14)
        expect36("USE_FULL_SCREEN_INTENT" !in m && "SYSTEM_ALERT_WINDOW" !in m)
    }
    println("V36 checks: $count36")
}
