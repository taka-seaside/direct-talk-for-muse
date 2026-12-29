// SPDX-License-Identifier: Apache-2.0
// Synthetic PCM, in-memory peer and virtual time only.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import jp.seaside.pibridge.AudioCore
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

private class BargeDriver {
    var now = 0L
    val engine = V6Engine()
    val events = mutableListOf<String>()
    val driver = VoiceCallDriver(engine, events::add, 45_000, { now }, { 0L })
    val protocol = VoiceProtocol("synthetic-call", { now }, driver)
    suspend fun ready() {
        driver.initialize(protocol)
        driver.onEvent(v6event("hatch.voice.session"))
        driver.prepared(protocol)
    }
    fun playing() { engine.localGate = true; engine.audibleOutput = true; engine.queued = 40 }
    fun frame(level: Double = 2000.0, gated: Boolean = true, pcm: ByteArray = ByteArray(1920) { 7 }, advance: Boolean = true) {
        engine.rawRms = level; engine.capture(pcm, gated)
        if (advance) now += 40
    }
    fun speech(level: Double = 2000.0) { repeat(18) { frame(level) } } // Six onset frames plus 480ms confirmation.
    fun count(label: String): Long = driver.stats().split(' ').first { it.startsWith("$label=") }.substringAfter('=').toLong()
}

private fun response(type: String = "response.created") = v6event(type) {
    put("response", buildJsonObject { put("id", "private-provider") })
}

private fun defaultBodyMs(): Long {
    // Inspect the real default constructor path, without starting audio or a connection.
    val call = VoiceCallSession(MusePairingRecord("synthetic", "synthetic", "synthetic"),
        MuseHttp { error("unused") }, LinkSocketFactory { _, _ -> error("unused") }, "0.8", V6Engine())
    val probe = VoiceCallSession::class.java.getDeclaredField("probe").apply { isAccessible = true }.get(call)
    val timings = VoiceAdmissionProbe::class.java.getDeclaredField("timings").apply { isAccessible = true }.get(probe)
    val driver = VoiceCallSession::class.java.getDeclaredField("driver").apply { isAccessible = true }.get(call)
    check(VoiceCallDriver::class.java.getDeclaredField("idleMs").apply { isAccessible = true }.getLong(driver) == 180_000L)
    return (timings as VoiceAdmissionProbe.Timings).bodyMs
}

internal suspend fun v08Checks() {
    test("v08 detector route floors and strict threshold boundary") {
        for ((bt, floor) in listOf(true to 250.0, false to 350.0)) {
            val d = BargeInDetector()
            repeat(3) { check(d.frame(floor, 0.0, bt, true, it * 40L).let { !it.fire && it.threshold == floor && it.streak == 0 }) }
            repeat(5) { check(!d.frame(floor + 1, 0.0, bt, true, 200 + it * 40L).fire) }
            check(d.frame(floor + 1, 0.0, bt, true, 400).fire)
        }
    }
    test("v08 detector relative threshold BT 0.20 and body 0.30") {
        for ((bt, threshold) in listOf(true to 2000.0, false to 3000.0)) {
            val d = BargeInDetector()
            repeat(3) { check(!d.frame(threshold, 10_000.0, bt, true, 0).fire) }
            check(d.frame(threshold + 1, 10_000.0, bt, true, 0).threshold == threshold)
            repeat(4) { check(!d.frame(threshold + 1, 10_000.0, bt, true, 40 + it * 40L).fire) }
            check(d.frame(threshold + 1, 10_000.0, bt, true, 200).fire)
        }
    }
    test("v08 detector below-threshold and ineligible frames break continuity") {
        // v0.31: one dip is tolerated, two in a row reset; ineligible resets at once.
        val d = BargeInDetector()
        repeat(4) { d.frame(2000.0, 0.0, false, true, it * 40L) }
        check(d.frame(350.0, 0.0, false, true, 160).streak == 4)
        check(d.frame(350.0, 0.0, false, true, 200).streak == 0)
        repeat(5) { check(!d.frame(2000.0, 0.0, false, true, 240 + it * 40L).fire) }
        check(d.frame(2000.0, 0.0, false, true, 440).fire)
        val e = BargeInDetector()
        repeat(4) { e.frame(2000.0, 0.0, false, true, 0) }
        check(e.frame(2000.0, 0.0, false, false, 40).streak == 0)
    }
    test("v08 refractory rejects 999ms and permits fresh streak at 1000ms") {
        val d = BargeInDetector()
        repeat(5) { d.frame(2000.0, 0.0, false, true, 0) }
        check(d.frame(2000.0, 0.0, false, true, 0).fire)
        repeat(3) { check(d.frame(2000.0, 0.0, false, true, 999).streak == 0) }
        repeat(5) { check(!d.frame(2000.0, 0.0, false, true, 1000).fire) }
        check(d.frame(2000.0, 0.0, false, true, 1000).fire)
    }
    test("v08 detector route reset preserves refractory and manual reset restarts it") {
        val d = BargeInDetector(); d.reset(100)
        d.reset()
        check(d.frame(2000.0, 0.0, true, true, 1099).streak == 0)
        check(d.frame(2000.0, 0.0, true, true, 1100).streak == 1)
        d.reset(1100)
        check(d.frame(2000.0, 0.0, true, true, 2099).streak == 0)
        check(d.frame(2000.0, 0.0, true, true, 2100).streak == 1)
    }
    test("v08 driver confirmed speech flushes and preroll copies preserve order without duplicates") {
        val h = BargeDriver(); h.ready(); h.playing()
        val reused = ByteArray(1920)
        for (value in 1..18) {
            reused.fill(value.toByte()); h.frame(pcm = reused); reused.fill(99)
            if (value < 18) check(h.driver.uplink.count() == 0 && h.engine.flushes == 0)
        }
        check(h.engine.flushes == 1 && h.count("bargeFire") == 1L && h.count("bargePreroll") == 18L)
        check(h.count("gateDrop") == 6L && h.count("bargeMaxStreak") == 6L)
        repeat(18) { i ->
            val frame = h.driver.uplink.poll()!!
            check(frame.pcm.all { it == (i + 1).toByte() })
            check(h.driver.uplink.current(frame, h.engine.localGated()))
        }
        check(h.driver.uplink.poll() == null)
    }
    test("v08 driver low frame clears old preroll") {
        val h = BargeDriver(); h.ready(); h.playing()
        repeat(2) { h.frame(pcm = ByteArray(1920) { 99 }) }; h.frame(100.0); h.frame(100.0)
        for (i in 1..18) h.frame(pcm = ByteArray(1920) { i.toByte() })
        repeat(18) { check(h.driver.uplink.poll()!!.pcm[0] == (it + 1).toByte()) }
        check(h.driver.uplink.count() == 0 && h.count("bargePreroll") == 18L)
    }
    for (source in listOf("audible", "queued")) {
        test("v08 $source alone enables remote playback detection") {
            val h = BargeDriver(); h.ready(); h.engine.localGate = true
            h.engine.audibleOutput = source == "audible"; h.engine.queued = if (source == "queued") 40 else 0
            h.speech(); check(h.count("bargeFire") == 1L)
        }
    }
    test("v08 fake peer receives one cancel and eighteen exact preroll appends") {
        var captureNow = 0L
        val f = V6Fixture(this, monotonic = { captureNow }, scenario = {
            readyAudio(); send(response()); awaitState { received.isEmpty() && "readyMs=" in call.stats() }
            // A following delta confirms the response.created event was consumed.
            send(v6audio()); awaitState { engine.inputs.size == 1 }
            engine.localGate = true; engine.audibleOutput = true; engine.rawRms = 2000.0
            val reused = ByteArray(1920)
            for (i in 1..18) { reused.fill(i.toByte()); engine.capture(reused, true); reused.fill(99); captureNow += 40 }
            awaitState { received.size >= 34 }
            check(received.count { it.string("type") == "response.cancel" } == 1)
            val appends = received.filter { it.string("type") == "input_audio_buffer.append" }
            check(appends.take(15).all { Base64.getDecoder().decode(it.string("audio")).contentEquals(ByteArray(1920)) })
            val frames = appends.drop(15)
            check(frames.size == 18)
            frames.forEachIndexed { i, e -> check(Base64.getDecoder().decode(e.string("audio")).all { it == (i + 1).toByte() }) }
            call.stop()
        })
        check(f.result().endCall)
        check(f.events.any { it == "Voice barge: fire=1 micRms=2000 playRms=0 thr=350 bt=0" })
        check("bargePreroll=18 " in f.call.stats())
    }
    test("v08 openResponse null flushes without cancel and next turn still plays") {
        var captureNow = 0L
        val f = V6Fixture(this, monotonic = { captureNow }, scenario = {
            readyAudio(); send(response()); send(v6audio()); send(response("response.done"))
            awaitState { engine.inputs.size == 1 }
            // The ordered marker ensures response.done has also been consumed.
            send(v6audio()); awaitState { engine.inputs.size == 2 }
            engine.localGate = true; engine.queued = 40; engine.rawRms = 2000.0
            repeat(18) { engine.capture(ByteArray(1920) { 7 }, true); captureNow += 40 }
            awaitState { received.size >= 33 }
            check(received.all { it.string("type") == "input_audio_buffer.append" } && engine.flushes == 1)
            send(v6audio()); send(v6speech()); send(v6turn())
            send(v6event("input_audio_buffer.speech_stopped")); send(response()); send(v6audio("next-provider"))
            awaitState { engine.inputs.size == 3 }
            check(engine.inputs.last().contentEquals(byteArrayOf(4, 1)))
            call.stop()
        })
        check(f.result().endCall && "fencedDrop=1 " in f.call.stats())
    }
    test("v08 delayed echo after loud then silent writes is below held threshold") {
        val peak = AudioCore.PlaybackRms()
        val loud = ByteArray(1920) { if (it % 2 == 0) 16 else 39 } // PCM 10000
        peak.wrote(loud, 0, loud.size, 0); peak.wrote(ByteArray(1920), 0, 1920, 40)
        val h = BargeDriver(); h.ready(); h.engine.bluetooth = true; h.playing()
        for (ms in listOf(200L, 240L, 280L)) {
            h.now = ms; h.engine.playRms = peak.value(ms, true); h.frame(2000.0)
        }
        check(h.engine.flushes == 0 && h.count("bargeFire") == 0L && h.count("echoMaxPlayRms") == 10_000L)
        check(h.count("bargePeakPermille") == 1000L && h.count("bargeMaxStreak") == 0L)
    }
    for (mode in listOf("not-ready", "mute", "hold", "speech", "cue", "ungated", "ending", "stop", "remote", "failed", "closing")) {
        test("v08 driver suppression $mode") {
            val h = BargeDriver()
            if (mode == "not-ready") { h.driver.initialize(h.protocol); h.engine.started.await() } else h.ready()
            h.playing()
            when (mode) {
                "mute" -> h.driver.setMuted(true)
                "hold" -> h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", true) })
                "speech" -> h.driver.onEvent(v6speech())
                "cue" -> { h.engine.audibleOutput = false; h.engine.queued = 0 }
                "ending" -> h.driver.beginEnding(false).await()
                "stop" -> h.driver.stop()
                "remote" -> h.driver.remoteStop()
                "failed" -> h.engine.fail()
                "closing" -> h.driver.closeAudio()
            }
            val before = h.engine.flushes
            if (mode in listOf("speech", "stop")) h.playing()
            repeat(18) { h.frame(gated = mode != "ungated") }
            check(h.count("bargeFire") == 0L && h.engine.flushes == before)
            h.driver.closeAudio()
        }
    }
    test("v08 eligibility gap resets streak and preroll") {
        val h = BargeDriver(); h.ready(); h.playing(); repeat(2) { h.frame() }
        h.driver.setMuted(true); h.frame(); h.driver.setMuted(false)
        repeat(17) { h.frame() }; check(h.count("bargeFire") == 0L)
        h.frame(); check(h.count("bargeFire") == 1L && h.count("bargePreroll") == 18L)
    }
    test("v08 manual interrupt clears streak starts refractory and clears speaking") {
        val h = BargeDriver(); h.ready(); h.playing(); repeat(2) { h.frame() }
        h.driver.onEvent(v6speech()); h.driver.interrupt(); h.playing()
        val interruptedAt = h.now
        h.now = interruptedAt + 999; h.frame(advance = false); check(h.count("bargeFire") == 0L)
        check(h.count("bargeCandidate") == 0L)
        h.now = interruptedAt + 1000; repeat(17) { h.frame() }; check(h.count("bargeFire") == 0L)
        h.frame(); check(h.count("bargeFire") == 1L)
    }
    test("v08 route switch discards prior streak and PCM without adding refractory") {
        val h = BargeDriver(); h.ready(); h.playing(); repeat(2) { h.frame(pcm = ByteArray(1920) { 99 }) }
        h.engine.bluetooth = true; repeat(17) { h.frame() }; check(h.count("bargeFire") == 0L)
        h.frame(); check(h.count("bargeFire") == 1L)
        repeat(18) { check(h.driver.uplink.poll()!!.pcm.all { it == 7.toByte() }) }
    }
    test("v08 driver refractory persists across route switch at 999 and ends at 1000") {
        val h = BargeDriver(); h.ready(); h.playing(); h.speech()
        val confirmedAt = h.now - 40
        h.playing(); h.engine.bluetooth = true; h.now = confirmedAt + 999; h.frame(advance = false)
        check(h.count("bargeFire") == 1L && h.count("bargeCandidate") == 1L)
        h.now = confirmedAt + 1000; h.speech(); check(h.count("bargeFire") == 2L)
    }
    for (done in listOf("response.done", "response.completed")) {
        test("v08 $done clears missing speech_stopped suppression") {
            val h = BargeDriver(); h.ready(); h.driver.onEvent(v6speech()); h.playing(); h.speech()
            check(h.count("bargeFire") == 0L)
            h.driver.onEvent(response(done)); h.speech(); check(h.count("bargeFire") == 1L)
        }
    }
    test("v08 echo maxima are paired and muted or nonremote frames excluded") {
        val h = BargeDriver(); h.ready(); h.playing(); h.engine.playRms = 10_000.0; h.frame(1000.0)
        h.engine.playRms = 4000.0; h.frame(1200.0)
        h.engine.playRms = 30_000.0; h.frame(500.0)
        h.driver.setMuted(true); h.frame(20_000.0); h.driver.setMuted(false)
        h.engine.audibleOutput = false; h.engine.queued = 0; h.frame(20_000.0)
        check(h.count("echoMaxRms") == 1200L && h.count("echoMaxPlayRms") == 4000L)
        check(h.count("bargePeakPermille") == 1000L && h.count("bargeMaxStreak") == 0L)
    }
    test("v08 burst warning at fifth fire includes exact 60-second boundary") {
        val h = BargeDriver(); h.ready()
        for (ms in listOf(0L, 15_000L, 30_000L, 45_000L, 60_000L)) {
            h.now = ms; h.playing(); h.speech()
            check(h.events.count { it == "Voice barge: burst=1" } == if (ms == 60_000L) 1 else 0)
        }
        check(h.count("bargeFire") == 5L)
    }
    test("v08 burst window evicts fires older than sixty seconds") {
        val h = BargeDriver(); h.ready()
        for (ms in listOf(0L, 15_000L, 30_000L, 45_000L, 60_001L)) { h.now = ms; h.playing(); h.speech() }
        check(h.count("bargeFire") == 5L && h.events.none { it == "Voice barge: burst=1" })
    }
    test("v08 real session default is 1800000ms and survives old five-minute limit") {
        val body = defaultBodyMs(); check(body == 1_800_000L)
        virtualCall(idleMs = 45_000, bodyMs = body) { f, clock, result ->
            f.send(v6turn()); clock.advanceBy(300_001)
            check(!result.isCompleted && f.ends.isEmpty())
            f.call.stop(); check(result.await().reason == "MANUAL_STOP")
        }
    }
    test("v08 overall boundary at 1800 seconds ends active turn exactly once") {
        virtualCall(idleMs = 45_000, bodyMs = defaultBodyMs()) { f, clock, result ->
            f.send(v6turn())
            // Keep each pump below the clock's bounded task guard; do not weaken that guard.
            repeat(17) { clock.advanceBy(100_000) }; clock.advanceBy(99_999)
            check(!result.isCompleted && f.ends.isEmpty())
            clock.advanceBy(1)
            check(result.await().reason == "OVERALL_TIMEOUT" && f.engine.endCues == 1 && clock.now == 1_800_000L)
        }
    }
    test("v08 unchanged idle ends at forty-five seconds under default overall") {
        virtualCall(idleMs = 45_000, bodyMs = defaultBodyMs()) { _, clock, result ->
            clock.advanceBy(44_999); check(!result.isCompleted)
            clock.advanceBy(1); check(result.await().reason == "IDLE_TIMEOUT" && clock.now == 45_000L)
        }
    }
    test("v08 firing renews idle activity while gated nonfiring RMS does not") {
        virtualCall(idleMs = 45_000, bodyMs = defaultBodyMs()) { f, clock, result ->
            clock.advanceBy(44_000)
            f.engine.localGate = true; f.engine.queued = 40; f.engine.rawRms = 2000.0
            repeat(18) {
                f.engine.capture(ByteArray(1920) { 7 }, true)
                if (it < 17) clock.advanceBy(40)
            }
            clock.advanceBy(0); check("bargeFire=1 " in f.call.stats())
            clock.advanceBy(44_980); check(!result.isCompleted)
            clock.advanceBy(20); check(result.await().reason == "IDLE_TIMEOUT" && clock.now == 89_680L)
        }
        virtualCall(idleMs = 45_000, bodyMs = defaultBodyMs()) { f, clock, result ->
            clock.advanceBy(44_000); f.engine.localGate = true; f.engine.queued = 40; f.engine.rawRms = 700.0
            repeat(3) { f.engine.capture(ByteArray(1920), true) }; f.engine.queued = 0
            clock.advanceBy(1000); check(result.await().reason == "IDLE_TIMEOUT")
        }
    }
}

fun main() = runBlocking { v08Checks(); println("PASS: v0.8 synthetic barge-in checks complete.") }
