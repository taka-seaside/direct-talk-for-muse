// SPDX-License-Identifier: Apache-2.0
// v0.32: deferred auto-close must not be forgotten when the queued
// trigger / mode switch expires or is dropped instead of starting.
package directtest

import gg.neighbor.musedive.core.link.PttResult
import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count32 = 0
private fun check32(name: String, block: () -> Unit) { block(); count32++; println("PASS v32 $name") }
private fun expect32(value: Boolean) { if (!value) error("expectation failed") }
private fun completed32(id: Long = 7) = PttProbeSnapshot(phase = PttPhase.COMPLETED,
    sessionId = id, automatic = true, result = PttResult.OK_REPLY)

fun main() {
    check32("deferred close waits while trigger queued") {
        val d = DeferredAutoClose(); d.defer(7, "queued-trigger")
        expect32(!d.shouldClose(completed32(), true, false, true, true))
        expect32(d.sessionId == 7L && d.reason == "queued-trigger")
    }
    check32("deferred close runs when queue clears") {
        val d = DeferredAutoClose(); d.defer(7, "queued-trigger")
        expect32(d.shouldClose(completed32(), false, false, true, true))
        expect32(d.sessionId == null)
    }
    check32("deferred close waits for mode switch queue") {
        val d = DeferredAutoClose(); d.defer(7, "queued-mode-switch")
        expect32(!d.shouldClose(completed32(), false, true, true, true))
        expect32(d.shouldClose(completed32(), false, false, true, true))
    }
    check32("superseded turn clears deferred close") {
        val d = DeferredAutoClose(); d.defer(7, "queued-trigger")
        expect32(!d.shouldClose(completed32(8), false, false, true, true))
        expect32(d.sessionId == null)
    }
    check32("auto off clears deferred close") {
        val d = DeferredAutoClose(); d.defer(7, "queued-trigger")
        expect32(!d.shouldClose(completed32(), false, false, false, true))
        expect32(d.sessionId == null)
    }
    check32("leaving main clears deferred close") {
        val d = DeferredAutoClose(); d.defer(7, "queued-trigger")
        expect32(!d.shouldClose(completed32(), false, false, true, false))
        expect32(d.sessionId == null)
    }
    check32("activity retries pending on render and rechecks deferred close") {
        val a = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect32("deferredClose.defer(p.sessionId, why)" in a)
        expect32("Auto: close deferred reason=" in a && "Auto: close after defer" in a)
        expect32("deferredCloseCheck" in a && "scheduleDeferredCloseCheck()" in a)
        expect32("auto.pending || auto.gracePending" in a)
    }
    check32("disabled switch keeps full alpha so ON stays readable") {
        val a = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect32("autoSwitch.alpha = 1f" in a)
    }
}
