// SPDX-License-Identifier: Apache-2.0
// v0.29: glasses trigger during a running PTT turn queues the next turn
// instead of being consumed as busy; grace survives stopped/paused firing;
// cooldown pends; switch ON stays ink-dark even while disabled.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count29 = 0
private fun check29(name: String, block: () -> Unit) { block(); count29++; println("PASS v29 $name") }
private fun expect29(value: Boolean) { if (!value) error("expectation failed") }

private fun cond29(auto: Boolean = true, active: Boolean = false, phase: VoicePhase = VoicePhase.IDLE,
    pttBusy: Boolean = false, voiceBusy: Boolean = false, coolingDown: Boolean = false) =
    AutoCallController.Conditions(auto, true, true, active, phase, false, true,
        busy = voiceBusy || pttBusy, pttBusy = pttBusy, voiceBusy = voiceBusy, coolingDown = coolingDown)

fun main() {
    check29("completed previous turn still auto starts on relaunch") {
        val a = AutoCallController(consumed = true)
        expect29(a.launch(false, true, false, cond29(), 0))
        expect29(a.gracePending && a.takeStart(cond29(), 1500))
    }
    check29("trigger during ptt speaking queues next turn") {
        val a = AutoCallController()
        expect29(!a.launch(false, true, false, cond29(active = true, pttBusy = true), 0))
        expect29(a.pending && a.lastReason == "pending-ptt-busy")
        // Still speaking: retry keeps the reservation.
        expect29(!a.retry(cond29(active = true, pttBusy = true), 5000) && a.pending)
        // Turn completed: retry schedules grace, then start fires.
        expect29(a.retry(cond29(), 6000) && a.gracePending)
        expect29(a.takeStart(cond29(), 7500))
    }
    check29("trigger during voice call never queues redial") {
        val a = AutoCallController()
        expect29(!a.launch(false, true, false,
            cond29(active = true, phase = VoicePhase.LISTENING, voiceBusy = true), 0))
        expect29(!a.pending && !a.gracePending && a.lastReason == "blocked-busy")
    }
    check29("auto off and notification never start or queue") {
        val a = AutoCallController()
        expect29(!a.launch(false, true, false, cond29(auto = false, active = true, pttBusy = true), 0))
        expect29(!a.pending && !a.gracePending)
        val b = AutoCallController()
        expect29(!b.launch(true, false, true, cond29(), 0) && !b.pending && !b.gracePending)
    }
    check29("cooldown pends until it clears") {
        val a = AutoCallController()
        expect29(!a.launch(true, false, false, cond29(coolingDown = true), 0))
        expect29(a.pending && a.lastReason == "pending-cooldown")
        expect29(!a.retry(cond29(coolingDown = true), 1000) && a.pending)
        expect29(a.retry(cond29(), 2000) && a.gracePending)
    }
    check29("ptt queue outlives reply wait but expires") {
        val a = AutoCallController()
        a.launch(false, true, false, cond29(active = true, pttBusy = true), 0)
        expect29(!a.retry(cond29(active = true, pttBusy = true), 120_000) && a.pending)
        expect29(!a.retry(cond29(), 181_000) && !a.pending && a.lastReason == "pending-expired")
    }
    check29("voice ending tail still pends") {
        val a = AutoCallController()
        expect29(!a.launch(true, false, false, cond29(active = true, phase = VoicePhase.ENDING), 0))
        expect29(a.pending)
        expect29(a.retry(cond29(), 1000) && a.gracePending)
    }
    check29("grace firing while stopped defers to resume") {
        val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect29("if ((!started || !resumed) && !auto.modeSwitchOrigin && !auto.assistOrigin)" in activity)
        expect29("auto.deferGrace(SystemClock.elapsedRealtime())" in activity)
        expect29("hasPendingRedial = auto.pending" in activity)
        expect29("close deferred reason=" in activity)
        val a = AutoCallController()
        expect29(a.launch(true, false, false, cond29(), 0))
        a.deferGrace(1500)
        expect29(a.gracePending && !a.takeStart(cond29(), 1600))
        expect29(a.resumeGrace(2000) && a.takeStart(cond29(), 3500))
    }
    check29("switch on stays ink dark in every switch") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        expect29("fun switchTrackDrawable(context: Context)" in tokens)
        expect29("SwitchTrackDrawable(context, ink)" in tokens && "SwitchTrackDrawable(context, switchOnTrackDisabled)" in tokens && "SwitchTrackDrawable(context, switchOffTrack)" in tokens)
        val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect29(activity.split("UiTokens.applySwitchStyle(this)").size - 1 == 4)
        expect29("fun switchThumbDrawable(context: Context)" in tokens)
    }
    check29("version owners") {
        expect29("versionCode=\"43\"" in File("AndroidManifest.xml").readText())
        expect29("direct-talk-v0.43.apk" in File("build.sh").readText())
    }
    println("V29Checks: $count29 PASS")
}
