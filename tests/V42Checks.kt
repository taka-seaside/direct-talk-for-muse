// SPDX-License-Identifier: Apache-2.0
// v0.42: consecutive pocket PTT. 1st assist trigger worked, 2nd was
// silent, 3rd reached standby without recording. Assist/voice-command
// grace must fire screen-off (explicit user action, like v0.36 mode
// switch), launcher grace still waits for resume, and a fresh trigger
// while grace is deferred must not be consumed as grace-already.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count42 = 0
private fun check42(name: String, block: () -> Unit) { block(); count42++; println("PASS v42 $name") }
private fun expect42(value: Boolean) { if (!value) error("expectation failed") }

private fun cond42(auto: Boolean = true, active: Boolean = false, pttBusy: Boolean = false,
    coolingDown: Boolean = false) =
    AutoCallController.Conditions(auto, true, true, active, VoicePhase.IDLE, false, true,
        busy = pttBusy, pttBusy = pttBusy, voiceBusy = false, coolingDown = coolingDown)

fun main() {
    check42("assist grace is never deferred by pause") {
        val a = AutoCallController()
        expect42(a.launch(false, true, false, cond42(), 0, assist = true))
        expect42(a.gracePending && a.assistOrigin)
        a.deferGrace(1000)
        expect42(!a.graceDeferred)
        expect42(a.takeStart(cond42(), 1500))
        expect42(!a.assistOrigin)
    }
    check42("launcher grace still defers until resume") {
        val a = AutoCallController()
        expect42(a.launch(false, true, false, cond42(), 0, assist = false))
        expect42(a.gracePending && !a.assistOrigin)
        a.deferGrace(1000)
        expect42(a.graceDeferred && !a.takeStart(cond42(), 2000))
        expect42(a.resumeGrace(3000) && a.takeStart(cond42(), 4500))
    }
    check42("fresh trigger while deferred is not consumed") {
        // 2nd trigger deferred screen-off; 3rd trigger arrives while the
        // deferred grace still exists. Old code: grace-already, then
        // resumeGrace expired it and the app sat at standby.
        val a = AutoCallController()
        expect42(a.launch(false, true, false, cond42(), 0))
        a.deferGrace(1500)
        expect42(a.graceDeferred)
        expect42(a.launch(false, true, false, cond42(), 40_000, assist = true))
        expect42(a.gracePending && !a.graceDeferred && a.assistOrigin)
        expect42(a.takeStart(cond42(), 41_500))
    }
    check42("duplicate trigger during live grace still grace-already") {
        val a = AutoCallController()
        expect42(a.launch(false, true, false, cond42(), 0, assist = true))
        expect42(!a.launch(false, true, false, cond42(), 500, assist = true))
        expect42(a.lastReason == "grace-already" && a.gracePending)
        expect42(a.takeStart(cond42(), 1500))
    }
    check42("assist pending keeps origin through retry") {
        val a = AutoCallController()
        expect42(!a.launch(false, true, false, cond42(active = true, pttBusy = true), 0, assist = true))
        expect42(a.pending && a.assistOrigin)
        expect42(a.retry(cond42(), 5000) && a.gracePending && a.assistOrigin)
        a.deferGrace(5500)
        expect42(!a.graceDeferred && a.takeStart(cond42(), 6500))
    }
    check42("cancel and toggle-on clear assist origin") {
        val a = AutoCallController()
        a.launch(false, true, false, cond42(), 0, assist = true)
        a.cancelGrace("user")
        expect42(!a.assistOrigin && !a.gracePending)
        val b = AutoCallController()
        expect42(b.toggleOn(cond42(), 0) && b.gracePending && !b.assistOrigin)
        b.deferGrace(100)
        expect42(b.graceDeferred)
    }
    check42("service gate and mic window wiring") {
        val svc = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        expect42("assistTrigger" in svc)
        expect42("app.activityVisible || modeSwitch || assistTrigger" in svc)
        expect42("reason=auto-ptt-window" in svc)
        expect42("180_000" in svc)
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect42("assist = kind == \"assist\"" in main)
        expect42("gate=\${when { origin -> \"explicit-command\"; assist -> \"assist-trigger\"" in main)
    }
    check42("manifest version 43, 14 permissions") {
        val m = File("AndroidManifest.xml").readText()
        expect42("versionCode=\"44\"" in m && "versionName=\"0.44\"" in m)
        expect42(m.split("uses-permission").size - 1 == 14)
        expect42("direct-talk-v0.44.apk" in File("build.sh").readText())
    }
    println("V42 checks: $count42")
}
