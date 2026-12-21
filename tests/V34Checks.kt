// SPDX-License-Identifier: Apache-2.0
// v0.34: launch mode must return to the default (lastMode) after a
// temporary mode switch. A retained COMPLETED PTT result previously
// forced PTT into exactly one extra launch.
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.MusePairingRecord
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

import gg.neighbor.musedive.core.ui.*

private var count34 = 0
private fun check34(name: String, block: () -> Unit) { block(); count34++; println("PASS v34 $name") }
private fun expect34(value: Boolean) { if (!value) error("expectation failed") }
private fun snap34(phase: PttPhase) = PttProbeSnapshot(phase = phase)

fun main() {
    check34("fresh launch after completed ptt returns to call default") {
        val d = decideLaunchMode(true, false, "assist", UiMode.PTT, null, UiMode.CALL,
            snap34(PttPhase.COMPLETED), false, false)
        expect34(d.mode == UiMode.CALL && d.reason == "default-lastmode" && d.clearCompletedPtt)
    }
    check34("fresh launch after completed ptt returns to ptt default") {
        val d = decideLaunchMode(true, false, "launcher", UiMode.CALL, null, UiMode.PTT,
            snap34(PttPhase.COMPLETED), false, false)
        expect34(d.mode == UiMode.PTT && d.clearCompletedPtt)
    }
    check34("relaunch into surviving activity returns to default") {
        val d = decideLaunchMode(false, true, "assist", UiMode.PTT, UiMode.PTT, UiMode.CALL,
            snap34(PttPhase.COMPLETED), false, false)
        expect34(d.mode == UiMode.CALL && d.clearCompletedPtt)
    }
    check34("active ptt turn is not hijacked") {
        val d = decideLaunchMode(true, false, "assist", UiMode.CALL, null, UiMode.CALL,
            snap34(PttPhase.RECORDING), false, false)
        expect34(d.mode == UiMode.PTT && d.reason == "active-ptt-turn" && !d.clearCompletedPtt)
    }
    check34("retry pending keeps ptt") {
        val d = decideLaunchMode(true, false, "launcher", UiMode.CALL, null, UiMode.CALL,
            snap34(PttPhase.RETRY_PENDING), false, false)
        expect34(d.mode == UiMode.PTT && d.reason == "retry-pending")
    }
    check34("active call and auto pending keep their mode") {
        expect34(decideLaunchMode(true, false, "assist", UiMode.PTT, null, UiMode.PTT,
            snap34(PttPhase.IDLE), true, false).mode == UiMode.CALL)
        val d = decideLaunchMode(false, true, "assist", UiMode.PTT, UiMode.PTT, UiMode.CALL,
            snap34(PttPhase.COMPLETED), false, true)
        expect34(d.mode == UiMode.PTT && d.reason == "auto-pending")
    }
    check34("recreation restores previous mode") {
        val d = decideLaunchMode(false, false, "launcher", UiMode.PTT, UiMode.PTT, UiMode.CALL,
            snap34(PttPhase.COMPLETED), false, false)
        expect34(d.mode == UiMode.PTT && d.reason == "recreated" && !d.clearCompletedPtt)
    }
    check34("notification tap keeps completed ptt view") {
        val d = decideLaunchMode(true, false, "notification", UiMode.CALL, null, UiMode.CALL,
            snap34(PttPhase.COMPLETED), false, false)
        expect34(d.mode == UiMode.PTT && d.reason == "notification-completed" && !d.clearCompletedPtt)
    }
    check34("reconnect fetch proceeds while refresh is deferred (call)") {
        val clock = VoiceTestClock(); val scope = CoroutineScope(SupervisorJob() + clock)
        var sockets = 0; val requests = mutableListOf<String>()
        val vms = """{"vm_list":[{"vm_id":"vm-test","vm_name":"Test VM","vm_ws_url":"wss://test.invalid/","vm_auth_token":"SYNTHETIC_VM","default":true}]}"""
        val conn = GadgetConnection(MusePairingRecord("SYNTHETIC_NODE","SYNTHETIC_ACCESS","SYNTHETIC_REFRESH"),
            MuseHttp { requests += it.method; HttpReply(200, vms.encodeToByteArray()) },
            LinkSocketFactory { _, _ -> sockets++; throw CancellationException("synthetic") },
            "0.34", { _, _ -> JsonObject(emptyMap()) },
            awaitMaintenance = {}, awaitRefresh = { while (true) delay(100) })
        val job = scope.async { runCatching { conn.run() } }
        clock.advanceBy(1000)
        expect34(requests.isNotEmpty() && sockets == 1)
        scope.cancel(); clock.advanceBy(1000)
    }
    check34("token refresh still deferred while call active") {
        val clock = VoiceTestClock(); val scope = CoroutineScope(SupervisorJob() + clock)
        var refreshBlocked = true; val requests = mutableListOf<String>()
        val answers = ArrayDeque(listOf(HttpReply(401, ByteArray(0)),
            HttpReply(200, """{"access_token":"SYNTHETIC_NEW_ACCESS","refresh_token":"SYNTHETIC_NEW_REFRESH"}""".encodeToByteArray()),
            HttpReply(401, ByteArray(0))))
        val conn = GadgetConnection(MusePairingRecord("SYNTHETIC_NODE","SYNTHETIC_ACCESS","SYNTHETIC_REFRESH"),
            MuseHttp { requests += it.url; answers.removeFirst() },
            LinkSocketFactory { _, _ -> throw CancellationException("synthetic") },
            "0.34", { _, _ -> JsonObject(emptyMap()) },
            awaitMaintenance = {}, awaitRefresh = { while (refreshBlocked) delay(100) })
        val job = scope.async { runCatching { conn.run() } }
        clock.advanceBy(5000)
        expect34(requests.size == 1) // fetch only; refresh not sent during call
        refreshBlocked = false; clock.advanceBy(5000)
        expect34(requests.size >= 2)
        scope.cancel(); clock.advanceBy(1000)
    }
    println("V34 checks: $count34")
}
