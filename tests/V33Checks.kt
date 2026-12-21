// SPDX-License-Identifier: Apache-2.0
// v0.33: mode-switch return path. A switch that ended the call flows into
// PTT recording when the auto toggle is ON; OFF (or no call ended) lands
// on PTT standby. The switch is temporary: it never rewrites
// lastMode, so the next launch returns to the default mode.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count33 = 0
private fun check33(name: String, block: () -> Unit) { block(); count33++; println("PASS v33 $name") }
private fun expect33(value: Boolean) { if (!value) error("expectation failed") }

private fun state33(voiceActive: Boolean = false, phase: VoicePhase = VoicePhase.IDLE,
    audioClosed: Boolean = true, auto: Boolean = true, ended: Boolean = true) =
    ModeSwitchState(UiMode.CALL, voiceActive, phase, audioClosed, false, true, true, false, true,
        autoEnabled = auto, endedCallForSwitch = ended)
private fun pending33() = PendingModeSwitch(UiMode.PTT, 0, 1)
private fun cond33(auto: Boolean = true, coolingDown: Boolean = false, permissions: Boolean = true) =
    AutoCallController.Conditions(auto, true, permissions, false, VoicePhase.IDLE, false,
        coolingDown = coolingDown)

fun main() {
    check33("return path records after call cleanup when auto on") {
        expect33(decideModeSwitch(pending33(),
            state33(voiceActive = true, phase = VoicePhase.SPEAKING, audioClosed = false), 0) ==
            ModeSwitchAction.END_CALL)
        expect33(decideModeSwitch(pending33(),
            state33(phase = VoicePhase.ENDING, audioClosed = false), 1000) == ModeSwitchAction.WAIT)
        expect33(decideModeSwitch(pending33(), state33(), 2000) ==
            ModeSwitchAction.APPLY_PTT_AND_RECORD)
    }
    check33("auto off lands on ptt standby without recording") {
        expect33(decideModeSwitch(pending33(), state33(auto = false), 0) ==
            ModeSwitchAction.APPLY_PTT_STANDBY)
    }
    check33("ptt command that ended no call lands on standby") {
        expect33(decideModeSwitch(pending33(), state33(ended = false), 0) ==
            ModeSwitchAction.APPLY_PTT_STANDBY)
        expect33(decideModeSwitch(pending33(), state33(auto = false, ended = false), 0) ==
            ModeSwitchAction.APPLY_PTT_STANDBY)
    }
    check33("queue schedules grace and start is taken after 1.5s") {
        val c = AutoCallController()
        expect33(c.queueModeSwitchPtt(cond33(), 10_000))
        expect33(c.gracePending && c.lastReason == "grace-mode-switch-ptt")
        expect33(!c.takeStart(cond33(), 11_000))
        expect33(c.takeStart(cond33(), 11_500))
    }
    check33("cooldown pends instead of dropping the recording") {
        val c = AutoCallController()
        expect33(!c.queueModeSwitchPtt(cond33(coolingDown = true), 0))
        expect33(c.pending)
        expect33(c.retry(cond33(), 5_000) && c.gracePending)
    }
    check33("missing permission does not queue a recording") {
        val c = AutoCallController()
        expect33(!c.queueModeSwitchPtt(cond33(permissions = false), 0))
        expect33(!c.pending && !c.gracePending)
    }
    check33("manual cancel during grace stops the recording") {
        val c = AutoCallController()
        expect33(c.queueModeSwitchPtt(cond33(), 0))
        c.cancelGrace("user")
        expect33(!c.gracePending && !c.pending && !c.takeStart(cond33(), 2_000))
    }
    check33("wiring records and switch stays temporary") {
        val a = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect33("APPLY_PTT_AND_RECORD" in a && "queueModeSwitchPtt(conditions()" in a)
        expect33("endedCallForSwitch = modeSwitchEndCallSentFor == pending.id" in a)
        expect33("autoEnabled = app.ui.autoCallAndClose" in a)
        // Temporary switch (user correction 2026-12-20): the command must
        // not rewrite lastMode; only the manual mode tap does, so the
        // next launch returns to the default mode.
        expect33(a.split("app.ui.lastMode =").size - 1 == 1)
        expect33("mode = selected; app.ui.lastMode = selected" in a)
    }
    println("V33 checks: $count33")
}
