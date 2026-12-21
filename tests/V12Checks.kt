// SPDX-License-Identifier: Apache-2.0
// v0.12 auto-start bugfix: transient blocks pend instead of vanishing, pause
// defers grace, switch-on schedules grace, reasons are recorded for diagnostics.
package directtest

import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.runBlocking

private fun eligible() = AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false)

fun main() = runBlocking {
    test("v12 launch blocked by cleanup pends and retries when idle") {
        val a = AutoCallController()
        check(!a.launch(true, false, false, eligible().copy(active = true, phase = VoicePhase.ENDING), 0))
        check(a.pending && a.lastReason.startsWith("pending-"))
        check(!a.retry(eligible().copy(active = true), 100) && a.pending)
        check(a.retry(eligible(), 200) && a.gracePending && !a.pending)
        check(!a.takeStart(eligible(), 1699) && a.takeStart(eligible(), 1700))
    }
    test("v12 launch blocked by permissions does not pend") {
        val a = AutoCallController()
        check(!a.launch(true, false, false, eligible().copy(permissions = false), 0) && !a.pending)
        check(a.lastReason == "blocked-permissions")
        check(!a.retry(eligible(), 500) && !a.gracePending)
    }
    test("v12 pending expires after the limit") {
        val a = AutoCallController()
        a.launch(true, false, false, eligible().copy(active = true), 0)
        check(a.pending && !a.retry(eligible(), AutoCallController.PENDING_LIMIT_MS + 1) && !a.pending)
        check(a.lastReason == "pending-expired")
    }
    test("v12 deferred grace expires after the limit") {
        val a = AutoCallController()
        check(a.launch(true, false, false, eligible(), 0))
        a.deferGrace(1000)
        check(!a.resumeGrace(1000 + AutoCallController.DEFER_LIMIT_MS + 1) && !a.gracePending)
        check(a.lastReason == "grace-defer-expired")
    }
    test("v12 permanent blocks do not pend") {
        for (c in listOf(eligible().copy(auto = false), eligible().copy(paired = false), eligible().copy(main = false))) {
            val a = AutoCallController()
            check(!a.launch(true, false, false, c, 0) && !a.pending && !a.gracePending)
            check(a.lastReason.startsWith("blocked-"))
        }
    }
    test("v12 pending dropped when auto turned off or leaving main") {
        val a = AutoCallController()
        a.launch(true, false, false, eligible().copy(active = true), 0)
        check(a.pending && !a.retry(eligible().copy(auto = false), 100) && !a.pending)
        val b = AutoCallController()
        b.launch(true, false, false, eligible().copy(active = true), 0) // v0.23: pairing/busy no longer pends
        check(b.pending && !b.retry(eligible().copy(main = false), 100) && !b.pending)
    }
    test("v12 user cancel clears pending and grace") {
        val a = AutoCallController()
        a.launch(true, false, false, eligible().copy(active = true), 0)
        a.cancelGrace("user")
        check(!a.pending && !a.retry(eligible(), 100) && a.lastReason == "cancel-user")
        val b = AutoCallController()
        check(b.launch(true, false, false, eligible(), 0))
        b.cancelGrace("switch-off")
        check(!b.gracePending && !b.takeStart(eligible(), 2000))
    }
    test("v12 pause defers grace and resume restarts the full window") {
        val a = AutoCallController()
        check(a.launch(true, false, false, eligible(), 0))
        a.deferGrace(0)
        check(a.gracePending && a.graceDeferred && !a.takeStart(eligible(), 5000))
        check(a.resumeGrace(10_000) && !a.graceDeferred)
        check(!a.takeStart(eligible(), 11_499) && a.takeStart(eligible(), 11_500))
    }
    test("v12 switch-on schedules grace with the same escape") {
        val a = AutoCallController()
        check(a.toggleOn(eligible(), 0) && a.gracePending && a.lastReason == "grace-toggle")
        check(!a.toggleOn(eligible(), 100))
        a.cancelGrace("user")
        check(!a.takeStart(eligible(), 2000))
    }
    test("v12 switch-on during cleanup pends") {
        val a = AutoCallController()
        check(!a.toggleOn(eligible().copy(phase = VoicePhase.ENDING, active = true), 0) && a.pending)
        check(a.retry(eligible(), 300) && a.takeStart(eligible(), 1800))
    }
    test("v12 blocked at fire time pends instead of vanishing") {
        val a = AutoCallController()
        check(a.launch(true, false, false, eligible(), 0))
        check(!a.takeStart(eligible().copy(active = true), 1500) && a.pending)
        check(a.retry(eligible(), 2000) && a.takeStart(eligible(), 3500))
    }
    test("v12 notification still suppresses and clears pending") {
        val a = AutoCallController()
        a.launch(true, false, false, eligible().copy(active = true), 0)
        check(a.pending)
        check(!a.launch(false, false, true, eligible(), 100) && !a.pending && !a.gracePending)
        check(a.lastReason == "notification")
    }
    test("v12 relaunch resets pending and consumed") {
        val a = AutoCallController()
        a.launch(true, false, false, eligible().copy(active = true), 0)
        check(a.pending)
        check(a.launch(false, true, false, eligible(), 100) && a.gracePending && !a.pending)
    }
    test("v12 recreation still never schedules") {
        val a = AutoCallController(consumed = true)
        check(!a.launch(false, false, false, eligible(), 0) && !a.pending && !a.gracePending)
    }
    test("v12 pending auto does not finish activity on stale ending") {
        val a = AutoCallController()
        a.launch(true, false, false, eligible().copy(active = true, phase = VoicePhase.ENDING), 0)
        check(a.pending)
        // ENDING -> IDLE while pending: retry path owns the next step, no finish.
        a.observe(VoiceSnapshot(phase = VoicePhase.ENDING, audioReady = true), true, true)
        check(!a.observe(VoiceSnapshot(), true, true))
    }
    test("v12 screenshot protection only on token step") {
        for (step in 1..5) check(SecureScreen.required(true, step) == (step == SecureScreen.TOKEN_STEP))
        for (step in 1..5) check(!SecureScreen.required(false, step))
        check(!SecureScreen.required(true, 0) && !SecureScreen.required(true, 6))
    }
    println("V12 checks done")
}
