// SPDX-License-Identifier: Apache-2.0
// Synthetic PCM, in-memory peer, and injected monotonic time only.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

private var passed44 = 0
private suspend fun v44(name: String, body: suspend () -> Unit) {
    body(); passed44++; println("PASS v44 $name")
}
private fun response44(type: String = "response.created", id: String = "private-provider") = v6event(type) {
    put("response", buildJsonObject { put("id", id) })
}
private class Barge44 {
    var now = 0L
    val engine = V6Engine()
    val driver = VoiceCallDriver(engine, {}, 180_000, { now }, { 0 })
    val protocol = VoiceProtocol("synthetic", { now }, driver)
    suspend fun ready() { driver.initialize(protocol); driver.prepared(protocol) }
    fun playing() { engine.localGate = true; engine.audibleOutput = true; engine.queued = 40 }
    fun frame(level: Double = 2000.0, value: Int = 7, step: Long = 40) {
        now += step; engine.rawRms = level
        engine.capture(ByteArray(1920) { value.toByte() }, engine.localGate)
    }
    fun candidate() { playing(); repeat(6) { frame(value = it + 1) }; check(engine.ducked) }
    fun stat(name: String) = driver.stats().split(' ').first { it.startsWith("$name=") }.substringAfter('=').toLong()
}
private suspend fun peer44(scope: CoroutineScope, body: suspend V6Fixture.((Long) -> Unit) -> Unit) {
    val time = AtomicLong()
    val f = V6Fixture(scope, monotonic = time::get, scenario = {
        readyAudio()
        body { time.addAndGet(it); Unit }
        call.stop()
    })
    check(f.result().endCall)
}
private fun V6Fixture.frame44(advance: (Long) -> Unit, level: Double = 2000.0, value: Int = 7) {
    advance(40); engine.rawRms = level
    val reused = ByteArray(1920) { value.toByte() }
    engine.capture(reused, engine.localGate); reused.fill(99)
}
private suspend fun V6Fixture.play44(created: Boolean = true) {
    if (created) send(response44())
    send(v6audio()); awaitState { engine.inputs.size == 1 }
    engine.localGate = true; engine.audibleOutput = true; engine.queued = 40
}

/** Assert the actual wire prefix, then return only copied/continuing capture. */
private fun quiet44(events: List<JsonObject>, cancels: Int = 1): List<JsonObject> {
    check(events.take(cancels).all { it.string("type") == "response.cancel" })
    val appends = events.drop(cancels)
    check(appends.size >= 15)
    appends.take(15).forEach {
        check(it.string("type") == "input_audio_buffer.append")
        check(Base64.getDecoder().decode(it.string("audio")).contentEquals(ByteArray(1920)))
    }
    return appends.drop(15)
}

fun main(args: Array<String>) = runBlocking {
    if (args.contentEquals(arrayOf("--handoff-only"))) { handoffChecks44(); return@runBlocking }
    v44("candidate ducks without flush or uplink and cough restores") {
        val h = Barge44(); h.ready(); h.candidate()
        check(h.engine.flushes == 0 && h.driver.uplink.count() == 0)
        h.frame(0.0); check(h.engine.ducked); repeat(12) { h.frame(0.0) }
        check(!h.engine.ducked && h.engine.flushes == 0 && h.stat("bargeFire") == 0L)
        check(h.engine.duckChanges == listOf(true, false))
        check(!h.driver.replyStalled(h.now + 20_000))
        h.driver.closeAudio()
    }
    v44("sustained speech confirms after 480ms with complete copied pre-roll") {
        val h = Barge44(); h.ready(); h.candidate()
        repeat(11) { h.frame(value = it + 7) }
        check(h.engine.ducked && h.engine.flushes == 0)
        h.frame(value = 18)
        check(!h.engine.ducked && h.engine.flushes == 1 && h.stat("bargeFire") == 1L)
        check(h.driver.uplink.count() == 18 && h.stat("overflowDrop") == 0L)
        repeat(18) { i -> check(h.driver.uplink.poll()!!.pcm.all { it == (i + 1).toByte() }) }
        h.driver.closeAudio()
    }
    v44("single valleys in onset and confirmation retain utterance head") {
        val h = Barge44(); h.ready(); h.playing()
        repeat(7) { h.frame(if (it == 1) 0.0 else 2000.0, it + 1) }
        check(h.engine.ducked)
        repeat(12) { h.frame(if (it == 5) 0.0 else 2000.0, it + 8) }
        check(h.stat("bargeFire") == 1L && h.driver.uplink.count() == 19)
        repeat(19) { i -> check(h.driver.uplink.poll()!!.pcm[0] == (i + 1).toByte()) }
        h.driver.closeAudio()
    }
    v44("duck cannot lower the confirmation threshold") {
        val h = Barge44(); h.ready(); h.engine.playRms = 4000.0; h.candidate()
        h.engine.playRms = 0.0
        repeat(13) { h.frame(1000.0) }
        check(!h.engine.ducked && h.stat("bargeFire") == 0L)
        h.driver.closeAudio()
    }
    v44("playback end releases candidate and current silence once as normal capture") {
        val h = Barge44(); h.ready(); h.candidate()
        h.engine.localGate = false; h.engine.audibleOutput = false; h.engine.queued = 0
        h.frame(0.0, value = 7)
        check(h.driver.uplink.count() == 7 && h.stat("bargePreroll") == 6L)
        check(!h.engine.ducked && h.engine.flushes == 0 && h.stat("bargeFire") == 0L)
        check(h.stat("bargeRestore") == 0L && h.engine.duckChanges == listOf(true, false))
        repeat(7) { i -> check(h.driver.uplink.poll()!!.pcm.all { it == (i + 1).toByte() }) }
        // With the candidate cleared, subsequent silence follows normal capture immediately.
        h.frame(0.0, value = 8)
        check(h.driver.uplink.count() == 1 && h.driver.uplink.poll()!!.pcm.all { it == 8.toByte() })
        check(h.engine.duckChanges == listOf(true, false))
        h.driver.closeAudio()
    }
    for (remaining in listOf("audible", "queued")) v44("candidate stays private while $remaining playback remains") {
        val h = Barge44(); h.ready(); h.candidate()
        h.engine.audibleOutput = remaining == "audible"
        h.engine.queued = if (remaining == "queued") 40 else 0
        h.frame(value = 7)
        check(h.engine.ducked && h.engine.flushes == 0 && h.driver.uplink.count() == 0)
        check(h.stat("bargeFire") == 0L && h.stat("bargeRestore") == 0L)
        h.driver.closeAudio()
    }
    v44("repeated cough candidates restore before subsequent speech confirms") {
        val h = Barge44(); h.ready()
        repeat(2) { h.candidate(); repeat(13) { h.frame(0.0) }; h.now += 1000 }
        h.candidate(); repeat(12) { h.frame() }
        check(h.engine.duckChanges == listOf(true, false, true, false, true, false))
        check(h.stat("bargeCandidate") == 3L && h.stat("bargeRestore") == 2L && h.stat("bargeFire") == 1L)
        check(h.driver.uplink.count() == 18 && h.engine.flushes == 1)
        h.driver.closeAudio()
    }
    for (mode in listOf("mute", "hold", "route", "manual", "stop", "remote", "ending", "close", "speech", "invalid", "failure")) {
        v44("candidate volume restores on $mode") {
            val h = Barge44(); h.ready(); h.candidate()
            when (mode) {
                "mute" -> h.driver.setMuted(true)
                "hold" -> h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", true) })
                "route" -> { h.engine.bluetooth = true; h.frame() }
                "manual" -> h.driver.interrupt()
                "stop" -> h.driver.stop()
                "remote" -> h.driver.remoteStop()
                "ending" -> h.driver.beginEnding(false).await()
                "close" -> h.driver.closeAudio()
                "speech" -> h.driver.onEvent(v6speech())
                "invalid" -> h.engine.capture(ByteArray(1), true)
                "failure" -> { h.engine.fail(); h.frame() }
            }
            check(!h.engine.ducked && h.stat("bargeFire") == 0L && h.driver.uplink.count() == 0)
            h.driver.closeAudio()
        }
    }
    v44("no playback does not create a candidate") {
        val h = Barge44(); h.ready(); repeat(25) { h.frame() }
        check(h.engine.duckChanges.isEmpty() && h.stat("bargeCandidate") == 0L)
        h.driver.closeAudio()
    }
    v44("gain failure cannot strand candidate or prevent ending and close") {
        val h = Barge44(); h.ready(); h.engine.duckFailure = true
        h.playing(); repeat(6) { h.frame() }
        check(h.protocol.failure.isCompleted && h.stat("bargeFire") == 0L)
        h.driver.stop(); h.driver.beginEnding(false).await(); h.driver.closeAudio()
        awaitState { h.engine.closes == 1 }
        val other = Barge44(); other.ready(); other.candidate(); other.engine.duckFailure = true
        other.driver.beginEnding(false).await(); other.driver.closeAudio()
        awaitState { other.engine.closes == 1 }
        check(other.protocol.failure.isCompleted)
    }
    v44("strict threshold and capture gap reject confirmation") {
        val c = BargeInConfirmation(); c.start(0, 600.0)
        check(c.frame(600.0, 500.0, true, 40) == BargeInConfirmation.Verdict.PENDING)
        repeat(11) { check(c.frame(600.0, 500.0, true, 80 + it * 40L) == BargeInConfirmation.Verdict.PENDING) }
        check(c.frame(600.0, 500.0, true, 520) == BargeInConfirmation.Verdict.RESTORE)
        c.start(0, 600.0)
        check(c.frame(2000.0, 600.0, true, 500) == BargeInConfirmation.Verdict.RESTORE)
        c.start(0, 600.0)
        repeat(30) { check(c.frame(2000.0, 600.0, true, 0) == BargeInConfirmation.Verdict.PENDING) }
        check(c.expired(121))
    }
    v44("stalled capture restores candidate in running session") {
        peer44(this) { advance ->
            play44(); repeat(6) { frame44(advance) }; check(engine.ducked)
            advance(121); awaitState { !engine.ducked }
            check(engine.flushes == 0 && received.isEmpty())
        }
    }
    for (created in listOf(true, false)) v44("cough sends no cancel and original response continues created=$created") {
        peer44(this) { advance ->
            play44(created); repeat(6) { frame44(advance) }
            check(engine.ducked && received.isEmpty() && engine.flushes == 0)
            repeat(13) { frame44(advance, 0.0) }
            check(!engine.ducked)
            if (!created) send(response44())
            send(v6audio()); awaitState { engine.inputs.size == 2 }
            check(received.isEmpty() && engine.flushes == 0)
        }
    }
    for (created in listOf(true, false)) v44("playback end flushes copied PCM without cancel created=$created") {
        peer44(this) { advance ->
            play44(created); repeat(9) { frame44(advance, value = it + 1) }
            check(engine.ducked && received.isEmpty())
            engine.localGate = false; engine.audibleOutput = false; engine.queued = 0
            frame44(advance, 0.0, value = 10)
            awaitState { received.size == 10 }
            check(!engine.ducked && engine.flushes == 0 && engine.duckChanges == listOf(true, false))
            received.forEachIndexed { i, e ->
                check(e.string("type") == "input_audio_buffer.append")
                check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() })
            }
            // No interrupt reservation: a late/current response can still deliver audio.
            if (!created) send(response44())
            send(v6audio()); awaitState { engine.inputs.size == 2 }
            frame44(advance, 0.0, value = 11); awaitState { received.size == 11 }
            check(received.none { it.string("type") == "response.cancel" })
            check(Base64.getDecoder().decode(received.last().string("audio")).all { it == 11.toByte() })
        }
    }
    v44("playback end releases held PCM before capture expiry without another callback") {
        peer44(this) { advance ->
            play44(); repeat(9) { frame44(advance, value = it + 1) }
            check(engine.ducked && received.isEmpty())
            engine.localGate = false; engine.audibleOutput = false; engine.queued = 0
            advance(121)
            awaitState { received.size == 9 && !engine.ducked }
            check(engine.flushes == 0 && engine.duckChanges == listOf(true, false))
            received.forEachIndexed { i, e ->
                check(e.string("type") == "input_audio_buffer.append")
                check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() })
            }
        }
    }
    v44("confirmed speech sends one cancel and all 18 exact appends") {
        peer44(this) { advance ->
            play44(); repeat(18) { frame44(advance, value = it + 1) }
            awaitState { received.size == 34 }
            check(received.first().string("type") == "response.cancel")
            val cancels = received.filter { it.string("type") == "response.cancel" }
            check(cancels.size == 1 && cancels.single().string("response_id") == "private-provider")
            val appends = quiet44(received.toList())
            check(appends.size == 18 && !engine.ducked && engine.flushes == 1)
            appends.forEachIndexed { i, e -> check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() }) }
            send(v6audio()); send(v6speech("next")); send(v6turn("next")); send(response44(id = "next-response")); send(v6audio("next-response"))
            awaitState { engine.inputs.size == 2 }
            check(received.count { it.string("type") == "response.cancel" } == 1)
        }
    }
    v44("confirmed candidate reserves late response without canceling the new turn") {
        peer44(this) { advance ->
            play44(false); repeat(18) { frame44(advance) }
            // Ordered downlink marker proves the candidate fired; no PCM may
            // overtake cancellation while the old identity is still missing.
            send(v6audio()); awaitState { "downCount=2 " in call.stats() }
            check(received.isEmpty())
            send(response44()); send(response44())
            awaitState { received.size == 34 }
            check(received.first().string("type") == "response.cancel")
            send(v6speech("next")); send(v6turn("next")); send(response44(id = "next-response")); send(v6audio("next-response"))
            awaitState { engine.inputs.size == 2 }
            check(received.count { it.string("type") == "response.cancel" } == 1 && !engine.ducked)
        }
    }
    v44("response completes during candidate then confirmation sends no cancel") {
        peer44(this) { advance ->
            play44(); repeat(6) { frame44(advance) }
            send(response44("response.done")); send(v6audio()); awaitState { engine.inputs.size == 2 }
            repeat(12) { frame44(advance) }
            awaitState { received.size == 33 }
            check(received.none { it.string("type") == "response.cancel" } && engine.flushes == 1 && !engine.ducked)
        }
    }
    for (lateIdentity in listOf(false, true)) v44("post-barge utterance starts a new turn after ordered cancel lateIdentity=$lateIdentity") {
        peer44(this) { advance ->
            send(v6speech("old-input")); send(v6turn("old-input", "old-message"))
            send(v6event("input_audio_buffer.speech_stopped"))
            play44(!lateIdentity)
            repeat(18) { frame44(advance, value = it + 1) }
            if (lateIdentity) {
                send(v6audio()); awaitState { "downCount=2 " in call.stats() }
                check(received.isEmpty()) { "New speech escaped before the late response could be cancelled" }
                send(response44())
            }
            awaitState { received.size == 34 }
            // A peer also needs an audio boundary, not just ordered cancellation.
            val suppressed = received.first().string("type") != "response.cancel" ||
                received.drop(1).take(15).any { Base64.getDecoder().decode(it.string("audio")).any { b -> b != 0.toByte() } }
            if (suppressed) send(v6event("hatch.voice.input_suppressed") { put("item_id", "new-input") })
            else {
                send(v6speech("new-input"))
                send(v6event("input_audio_buffer.speech_stopped"))
                send(v6turn("new-input", "new-message"))
            }
            check(!suppressed) { "Peer would suppress the post-barge utterance" }
            val appends = quiet44(received.toList())
            check(appends.size == 18)
            appends.forEachIndexed { i, e ->
                check(e.string("type") == "input_audio_buffer.append")
                check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() })
            }
            send(response44(id = "new-response")); send(v6audio("new-response", byteArrayOf(8, 2)))
            awaitState { engine.inputs.size == 2 }
            check(engine.inputs.last().contentEquals(byteArrayOf(8, 2)))
            // Replayed old creation, suppression, completion and audio must not
            // cancel, flush or fence the newly confirmed turn.
            send(response44()); send(v6event("hatch.voice.input_suppressed") { put("item_id", "old-input") })
            send(response44("response.done")); send(v6audio())
            send(v6audio("new-response", byteArrayOf(9, 3)))
            awaitState { engine.inputs.size == 3 }
            check(engine.inputs.last().contentEquals(byteArrayOf(9, 3)))
            check(received.count { it.string("type") == "response.cancel" } == 1)
            frame44(advance, value = 19); frame44(advance, 0.0, value = 0)
            awaitState { received.size == 36 }
            check(Base64.getDecoder().decode(received[34].string("audio")).all { it == 19.toByte() })
            check(Base64.getDecoder().decode(received[35].string("audio")).all { it == 0.toByte() })
        }
    }
    v44("new speech boundary does not inherit an unresolved old cancel reservation") {
        peer44(this) { advance ->
            send(v6speech("old-input")); send(v6turn("old-input", "old-message"))
            send(v6event("input_audio_buffer.speech_stopped")); play44(false)
            repeat(18) { frame44(advance, value = it + 1) }
            send(v6audio()); awaitState { "downCount=2 " in call.stats() }
            check(received.isEmpty())
            // A fresh server speech boundary can also resolve the handoff.
            send(v6speech("new-input")); send(v6turn("new-input", "new-message"))
            send(response44(id = "new-response")); send(v6audio("new-response"))
            awaitState { received.size == 33 && engine.inputs.size == 2 }
            check(quiet44(received.toList(), cancels = 0).size == 18)
            send(v6event("response.created") {
                put("item_id", "old-input")
                put("response", buildJsonObject { put("id", "late-old-response") })
            })
            awaitState { received.size == 34 }
            check(received.last().string("response_id") == "late-old-response")
            send(v6audio("late-old-response")); send(v6audio("new-response"))
            awaitState { engine.inputs.size == 3 }
            check(received.count { it.string("type") == "response.cancel" } == 1)
        }
    }
    v44("late tagged completion releases post-barge PCM without cancelling completed work") {
        peer44(this) { advance ->
            send(v6speech("old-input")); send(v6turn("old-input", "old-message"))
            send(v6event("input_audio_buffer.speech_stopped")); play44(false)
            repeat(18) { frame44(advance, value = it + 1) }
            send(v6audio()); awaitState { "downCount=2 " in call.stats() }
            check(received.isEmpty())
            send(v6event("response.done") {
                put("item_id", "old-input")
                put("response", buildJsonObject { put("id", "private-provider") })
            })
            awaitState { received.size == 33 }
            check(quiet44(received.toList(), cancels = 0).size == 18)
            send(response44()); send(v6audio())
            send(v6speech("new-input")); send(v6turn("new-input", "new-message"))
            send(response44(id = "new-response")); send(v6audio("new-response"))
            awaitState { engine.inputs.size == 2 }
            check(received.none { it.string("type") == "response.cancel" })
        }
    }
    v44("stop completes while waiting for a late interrupted response identity") {
        peer44(this) { advance ->
            play44(false); repeat(18) { frame44(advance) }
            send(v6audio()); awaitState { "downCount=2 " in call.stats() }
            check(received.isEmpty())
            call.stop()
        }
    }
    handoffChecks44()
    println("PASS: $passed44 v0.44 checks.")
}

private suspend fun CoroutineScope.handoffChecks44() {
    for (late in listOf(false, true)) v44("peer gets a paced quiet boundary before speech without a cancel ACK late=$late") {
        virtualCall(idleMs = 180_000) { f, clock, result ->
            f.send(v6speech("old-input")); f.send(v6turn("old-input", "old-message"))
            f.send(v6event("input_audio_buffer.speech_stopped"))
            if (!late) f.send(response44())
            f.send(v6audio()); clock.advanceBy(0)
            f.engine.localGate = true; f.engine.audibleOutput = true; f.engine.queued = 40
            repeat(18) { i -> f.frame44({ clock.advanceBy(it) }, value = i + 1) }
            clock.advanceBy(0)
            if (late) {
                check(f.received.isEmpty())
                clock.advanceBy(250); check(f.received.isEmpty())
                f.send(response44()); clock.advanceBy(0)
            }
            val cancelledAt = clock.now
            // Model a peer that processes cancellation asynchronously (120ms)
            // and requires 600ms quiet PCM to close the previous VAD segment.
            // A socket write, a wall-clock delay alone, or a burst of zeros fails.
            check(f.received.size == 2 && f.received.first().string("type") == "response.cancel") {
                "Speech crossed the handoff before a paced quiet boundary"
            }
            repeat(15) { i ->
                val last = f.received.last()
                check(last.string("type") == "input_audio_buffer.append")
                check(Base64.getDecoder().decode(last.string("audio")).contentEquals(ByteArray(1920)))
                check(clock.now - cancelledAt == i * 40L)
                clock.advanceBy(39); check(f.received.size == i + 2)
                clock.advanceBy(1)
                if (i < 14) check(f.received.size == i + 3)
            }
            val accepted = clock.now - cancelledAt >= 120 && f.received.size == 34 &&
                quiet44(f.received.toList()).size == 18
            if (!accepted) f.send(v6event("hatch.voice.input_suppressed") { put("item_id", "new-input") })
            check(accepted) { "Peer suppressed speech without a processed cancel and quiet boundary" }
            quiet44(f.received.toList()).forEachIndexed { i, e ->
                check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() })
            }
            // No response.done/completed ACK was required to send the new speech.
            f.send(v6speech("new-input")); f.send(v6turn("new-input", "new-message"))
            f.send(response44(id = "new-response")); f.send(v6audio("new-response")); clock.advanceBy(0)
            check(f.engine.inputs.size == 2 && f.events.any { it == "Voice barge: quietComplete=1" })
            check("bargeQuiet=15 " in f.call.stats())
            f.call.stop(); check(result.await().endCall)
        }
    }
    v44("continuing capture during quiet preserves all 18 onset and 15 following frames") {
        virtualCall(idleMs = 180_000) { f, clock, result ->
            f.send(response44()); f.send(v6audio()); clock.advanceBy(0)
            f.engine.localGate = true; f.engine.audibleOutput = true; f.engine.queued = 40
            repeat(18) { i -> f.frame44({ clock.advanceBy(it) }, value = i + 1) }
            clock.advanceBy(0)
            repeat(15) { i -> f.frame44({ clock.advanceBy(it) }, value = i + 19) }
            clock.advanceBy(0)
            val speech = quiet44(f.received.toList())
            check(speech.size == 33 && "overflowDrop=0 " in f.call.stats())
            speech.forEachIndexed { i, e -> check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() }) }
            f.call.stop(); check(result.await().endCall)
        }
    }
    v44("tagged old cancellation during the quiet handoff restarts the full interval") {
        virtualCall(idleMs = 180_000) { f, clock, result ->
            f.send(v6speech("old-input")); f.send(v6turn("old-input", "old-message"))
            f.send(v6event("input_audio_buffer.speech_stopped")); f.send(v6audio()); clock.advanceBy(0)
            f.engine.localGate = true; f.engine.audibleOutput = true; f.engine.queued = 40
            repeat(18) { f.frame44({ clock.advanceBy(it) }) }; clock.advanceBy(0)
            check(f.received.isEmpty())
            f.send(v6speech("new-input")); clock.advanceBy(0)
            clock.advanceBy(560)
            check(f.received.size == 15)
            // A tagged old identity arrives during the final quiet-frame delay.
            f.send(v6event("response.created") {
                put("item_id", "old-input"); put("response", buildJsonObject { put("id", "late-old-response") })
            }); clock.advanceBy(40)
            check(f.received[15].string("response_id") == "late-old-response")
            check(f.received.size == 17)
            clock.advanceBy(599); check(f.received.size == 31)
            check(f.received.filter { it.string("type") == "input_audio_buffer.append" }.all {
                Base64.getDecoder().decode(it.string("audio")).contentEquals(ByteArray(1920))
            })
            clock.advanceBy(1)
            check(quiet44(f.received.drop(15), cancels = 1).size == 18)
            f.send(v6turn("new-input", "new-message")); f.send(response44(id = "new-response"))
            f.send(v6audio("new-response")); clock.advanceBy(0)
            check(f.engine.inputs.size == 2 && f.received.count { it.string("type") == "response.cancel" } == 1)
            f.call.stop(); check(result.await().endCall)
        }
    }
    v44("protected prefix stays bounded and invalidates polled pre-barge PCM") {
        val q = VoiceUplink(); q.ready(); q.capture(ByteArray(1920) { 99 }, false)
        val old = q.poll()!!; q.beginBarge(); check(!q.current(old, false))
        repeat(32) { i -> q.capture(ByteArray(1920) { (i + 1).toByte() }, false, retain = true) }
        repeat(40) { i -> q.capture(ByteArray(1920) { (i + 40).toByte() }, false) }
        check(q.count() == 64 && q.overflowDrops == 8L)
        repeat(32) { check(q.poll()!!.pcm[0] == (it + 1).toByte()) }
        repeat(32) { check(q.poll()!!.pcm[0] == (it + 48).toByte()) }
        check(q.poll() == null)
    }
    for (mode in listOf("mute", "hold", "gate", "stop", "remote")) v44("quiet handoff respects $mode and never replays invalidated speech") {
        virtualCall(idleMs = 180_000) { f, clock, result ->
            f.send(response44()); f.send(v6audio()); clock.advanceBy(0)
            f.engine.localGate = true; f.engine.audibleOutput = true; f.engine.queued = 40
            repeat(18) { f.frame44({ clock.advanceBy(it) }) }; clock.advanceBy(0)
            check(f.received.size == 2)
            when (mode) {
                "mute" -> f.call.setMuted(true)
                "hold" -> f.send(v6event("hatch.voice.switch_input_hold") { put("held", true) })
                "gate" -> { f.engine.localGate = true; f.engine.capture(ByteArray(1920), true) }
                "stop" -> f.call.stop()
                "remote" -> f.send(v6event("conversation.item.added") {
                    put("item", buildJsonObject { put("type", "session_control"); put("call_id", "private-control"); put("name", "stop") })
                })
            }
            clock.advanceBy(0); val before = f.received.size
            clock.advanceBy(1000)
            if (mode in listOf("hold", "gate", "stop", "remote")) check(f.received.size == before)
            check(f.received.drop(1).all { Base64.getDecoder().decode(it.string("audio")).contentEquals(ByteArray(1920)) })
            if (mode == "hold") f.send(v6event("hatch.voice.switch_input_hold") { put("held", false) })
            if (mode == "gate") f.engine.localGate = false
            if (mode == "mute") f.call.setMuted(false)
            clock.advanceBy(1000)
            check(f.received.drop(1).all { Base64.getDecoder().decode(it.string("audio")).contentEquals(ByteArray(1920)) })
            if (mode !in listOf("stop", "remote")) {
                f.engine.capture(ByteArray(1920) { 8 }, false); clock.advanceBy(0)
                check(Base64.getDecoder().decode(f.received.last().string("audio")).all { it == 8.toByte() })
                f.call.stop()
            }
            check(result.await().endCall)
        }
    }
    v44("manual interrupt adds no quiet prefix and suppression diagnostics contain no peer values") {
        virtualCall(idleMs = 180_000) { f, clock, result ->
            f.send(response44()); clock.advanceBy(0); f.call.interrupt(); clock.advanceBy(0)
            f.engine.capture(ByteArray(1920) { 9 }, false); clock.advanceBy(0)
            check(f.received.size == 2 && f.received.first().string("type") == "response.cancel")
            check(Base64.getDecoder().decode(f.received.last().string("audio")).all { it == 9.toByte() })
            f.send(v6event("hatch.voice.input_suppressed") { put("item_id", "private-item"); put("reason", "private-error") })
            clock.advanceBy(0)
            check(f.events.single { it.startsWith("Voice input:") } == "Voice input: suppressed=1")
            check("inputSuppressed=1 " in f.call.stats() && "bargeQuiet=0 " in f.call.stats())
            f.call.stop(); check(result.await().endCall)
        }
    }
}
