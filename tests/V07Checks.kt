// SPDX-License-Identifier: Apache-2.0
// Synthetic PCM, fake peer and deterministic time only; no device or service.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.CountDownLatch

private fun settled() = v6event("hatch.voice.turn_settled") { put("response_message_id", "private-message") }
private fun remoteEnd() = v6event("conversation.item.added") {
    put("item", buildJsonObject { put("type", "session_control"); put("name", "stop"); put("call_id", "private-control") })
}
private class CueDriver(val idleMs: Long = 45_000) {
    var now = 0L
    val engine = V6Engine()
    val driver = VoiceCallDriver(engine, {}, idleMs, { now }, { 0L })
    val protocol = VoiceProtocol("synthetic-call", { now }, driver)
    suspend fun ready() {
        driver.initialize(protocol); driver.onEvent(v6event("hatch.voice.session")); driver.prepared(protocol)
    }
    fun turn() = driver.onEvent(v6turn())
    fun settle() = driver.onEvent(settled())
}

internal suspend fun v07Checks() {
    test("v07 START called once after readiness and audio merge") {
        val f = V6Fixture(this, scenario = { readyAudio(); call.stop() })
        check(f.result().endCall && f.engine.beeps == 1)
    }
    test("v07 readiness failure does not invoke START or END") {
        val f = V6Fixture(this, status = 403)
        check(!f.result().admission && f.engine.beeps == 0 && f.engine.endCues == 0)
    }
    test("v07 unready manual stop does not invoke END") {
        val f = V6Fixture(this, sendReady = false, scenario = { delay(20); call.stop() })
        check(f.result().endCall && f.engine.endCues == 0)
    }
    test("v07 duplicate manual stop invokes END once on background worker before close") {
        val f = V6Fixture(this, scenario = { readyAudio(); call.stop(); call.stop() })
        check(f.result().let { it.endCall && it.reason == "MANUAL_STOP" })
        awaitState { f.engine.closes == 1 }
        check(f.engine.endCues == 1 && f.ends.size == 1 && f.engine.endThread.startsWith("voice-"))
        check(f.engine.order.indexOf("flush") < f.engine.order.indexOf("end"))
        check(f.engine.order.indexOf("endComplete") < f.engine.order.indexOf("close"))
    }
    test("v07 remote stop drains remote queue before END once") {
        virtualCall(idleMs = 45_000) { f, clock, result ->
            f.engine.queued = 90; f.send(remoteEnd()); clock.advanceBy(40)
            check(f.engine.endCues == 0 && f.ends.isEmpty())
            f.engine.queued = 0; clock.advanceBy(20)
            check(result.await().reason == "REMOTE_STOP" && f.engine.endCues == 1)
        }
    }
    test("v07 cue-only capture gate does not extend remote drain") {
        virtualCall(idleMs = 45_000) { f, clock, result ->
            f.engine.localGate = true; f.engine.queued = 0; f.send(remoteEnd()); clock.advanceBy(20)
            check(result.await().reason == "REMOTE_STOP" && clock.now <= 20)
        }
    }
    test("v07 idle expiry invokes END exactly once") {
        virtualCall(idleMs = 45_000, bodyMs = 120_000) { f, clock, result ->
            clock.advanceBy(45_000)
            check(result.await().reason == "IDLE_TIMEOUT" && f.engine.endCues == 1)
        }
    }
    test("v07 overall expiry invokes END exactly once during active turn") {
        virtualCall(idleMs = 45_000, bodyMs = 20_000) { f, clock, result ->
            f.send(v6turn()); clock.advanceBy(20_000)
            check(result.await().reason == "OVERALL_TIMEOUT" && f.engine.endCues == 1)
        }
    }
    test("v07 communication protocol error after ready invokes END once and preserves ACK") {
        val f = V6Fixture(this, scenario = { readyAudio(); send(v6audio(bytes = ByteArray(3))) })
        check(f.result().let { !it.admission && it.endCall && it.reason == "AUDIO_FORMAT" })
        check(f.engine.endCues == 1 && f.ends.size == 1)
    }
    test("v07 audio failure is fail-fast and skips END while retaining ACK cleanup") {
        val f = V6Fixture(this, scenario = { readyAudio(); engine.fail() })
        check(f.result().let { it.endCall && it.reason == "AUDIO_INIT" } && f.engine.endCues == 0)
    }
    test("v07 failed END cue leaves valid ACK verdict unchanged") {
        val e = V6Engine().apply { endFailure = true }
        val f = V6Fixture(this, engine = e, scenario = { readyAudio(); call.stop() })
        check(f.result().endCall && e.endCues == 1)
    }
    test("v07 successful END cue cannot repair invalid ACK") {
        val f = V6Fixture(this, ackOk = false, scenario = { readyAudio(); call.stop() })
        check(!f.result().endCall && f.engine.endCues == 1)
    }
    test("v07 ACK completes while END worker blocks and close waits for END") {
        val latch = CountDownLatch(1)
        val e = V6Engine().apply { endGate = latch }
        val f = V6Fixture(this, engine = e, scenario = { readyAudio(); call.stop() })
        val result = async { f.result() }
        try {
            awaitState { f.events.any { it.startsWith("Voice end: PASS") } && e.endCues == 1 }
            check(!result.isCompleted && e.closes == 0)
            latch.countDown()
            check(result.await().endCall)
            awaitState { e.closes == 1 }
        } finally { latch.countDown() }
    }
    test("v07 wedged END worker is bounded at 2500ms while ACK remains successful") {
        val latch = CountDownLatch(1)
        val e = V6Engine().apply { endGate = latch }
        try {
            virtualCall(idleMs = 45_000, engine = e) { f, clock, result ->
                f.call.stop(); clock.advanceBy(0)
                awaitState { clock.advanceBy(0); e.endCues == 1 && f.events.any { it.startsWith("Voice end: PASS") } }
                clock.advanceBy(2499); check(!result.isCompleted && e.closes == 0)
                clock.advanceBy(1)
                check(result.await().endCall && clock.now == 2500L)
                awaitState { e.closes == 1 }
                check(f.events.any { it == "Voice cue: endTimeout=1" })
            }
        } finally { latch.countDown() }
    }
    test("v07 completed END still waits for slow ACK before closing audio") {
        val f = V6Fixture(this, ackDelayMs = 250, scenario = { readyAudio(); call.stop() })
        val result = async { f.result() }
        awaitState { "endComplete" in f.engine.order && f.ends.isNotEmpty() }
        check(!result.isCompleted && f.engine.closes == 0)
        check(result.await().endCall)
        awaitState { f.engine.closes == 1 }
        check(f.engine.order.indexOf("endComplete") < f.engine.order.indexOf("close"))
    }
    test("v07 duplicate ending requests share one bounded END operation") {
        val h = CueDriver(); h.ready()
        val first = h.driver.beginEnding(false)
        val duplicate = h.driver.beginEnding(false)
        check(first === duplicate); first.await(); check(h.engine.endCues == 1)
    }
    // v0.11 removes THINK scheduling tests; start/end lifecycle and local gate checks remain.
    test("v11 active and settled turns never schedule another local cue") {
        val h = CueDriver(); h.ready(); h.turn()
        h.now = 12_000; check(h.driver.snapshot().phase == gg.neighbor.musedive.core.ui.VoicePhase.THINKING)
        h.settle(); h.now = 23_000
        check(h.engine.beeps == 1 && h.engine.endCues == 0)
        h.driver.closeAudio()
    }
    test("v11 settled waiting still expires idle without a local thinking cue") {
        virtualCall(idleMs = 45_000, bodyMs = 120_000) { f, clock, result ->
            f.send(v6turn()); f.send(settled()); clock.advanceBy(45_000)
            check(result.await().reason == "IDLE_TIMEOUT" && f.engine.beeps == 1 && f.engine.endCues == 1)
        }
    }
    test("v07 local cue gate discards capture but inter-cue capture remains sendable") {
        val f = V6Fixture(this, scenario = {
            readyAudio(); engine.localGate = true; engine.capture(ByteArray(1920) { 3 }, true)
            delay(20); check(received.isEmpty())
            engine.localGate = false; engine.capture(ByteArray(1920) { 3 }, false)
            firstAppend.await(); call.stop()
        })
        check(f.result().endCall && f.received.count { it.string("type") == "input_audio_buffer.append" } == 1)
    }
}

fun main() = runBlocking { v07Checks(); println("PASS: v0.7 synthetic cue checks complete.") }
