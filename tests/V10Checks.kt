// SPDX-License-Identifier: Apache-2.0
// Synthetic RMS/PCM, in-memory peer and injected monotonic time only.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

private typealias Evidence = IdleActivityDetector.Evidence
private fun IdleActivityDetector.frames(rms: Double, count: Int = 3, now: Long = 0, bt: Boolean = true): Evidence? {
    var result: Evidence? = null
    repeat(count) { result = frame(rms, bt, true, now) }
    return result
}
private fun fields(stats: String) = stats.split(' ').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
private fun metric(stats: String, name: String) = fields(stats).getValue(name).toLong()
private fun settle() = v6event("hatch.voice.turn_settled") { put("response_message_id", "private-message") }
private fun responseEvent(type: String) = v6event(type) { put("response", buildJsonObject { put("id", "private-provider") }) }

private class IdleDriver {
    var now = 0L
    val engine = V6Engine()
    val events = mutableListOf<String>()
    val driver = VoiceCallDriver(engine, events::add, 180_000, { now }, { 0L })
    val protocol = VoiceProtocol("synthetic-call", { now }, driver)
    suspend fun ready() {
        driver.initialize(protocol)
        driver.onEvent(v6event("hatch.voice.session"))
        driver.prepared(protocol)
    }
    fun frame(rms: Double = 500.0, gated: Boolean = engine.localGate, size: Int = 1920) {
        engine.rawRms = rms; engine.capture(ByteArray(size), gated)
    }
    fun frames(rms: Double = 500.0, count: Int = 3) { repeat(count) { frame(rms) } }
    fun speech() = driver.onEvent(v6speech())
    fun value(name: String) = metric(driver.stats(), name)
    fun last() = fields(driver.stats()).getValue("idleLast")
}

internal suspend fun v10Checks() {
    for ((bt, threshold) in listOf(true to 800.0, false to 900.0)) {
        test("v10 strong strict boundary and third consecutive frame bt=$bt") {
            val d = IdleActivityDetector()
            check(d.frames(threshold, bt = bt) == null && d.streakMax == 0)
            check(d.frames(threshold + 1, 2, bt = bt) == null)
            check(d.frame(threshold + 1, bt, true, 80) == Evidence.VOICE)
            check(d.micVoice == 1L && d.micWeak == 0L && d.weakOnly == 1L && d.streakMax == 3)
        }
    }
    for (count in 1..2) {
        test("v10 isolated 2000 RMS spike of $count frames cannot renew idle") {
            val d = IdleActivityDetector()
            check(d.frames(2000.0, count) == null)
            check(d.frame(0.0, true, true, 80) == null && d.micVoice == 0L && d.streakMax == count)
        }
    }
    test("v10 below-threshold frame breaks the strong streak") {
        val d = IdleActivityDetector()
        d.frames(801.0, 2); d.frames(800.0, 1)
        check(d.frames(801.0, 2) == null && d.frames(801.0, 1) == Evidence.VOICE)
    }
    test("v10 strong cooldown suppresses only counts at 1999 and permits at 2000") {
        val d = IdleActivityDetector()
        check(d.frames(2000.0) == Evidence.VOICE)
        check(d.frames(3000.0, 1, 1999) == Evidence.VOICE && d.micVoice == 1L)
        check(d.frames(4000.0, 1, 2000) == Evidence.VOICE && d.micVoice == 2L)
        check(d.micMax == 4000.0 && d.streakMax == 5 && d.windowWeakMax == 5 && d.histogram[7] == 5L)
    }
    test("v10 idle detector parameters are independently configurable") {
        val d = IdleActivityDetector(IdleActivityDetector.Config(bluetoothThreshold = 1200.0,
            bodyThreshold = 1300.0, strongFrames = 4, weakThreshold = 600.0, windowFrames = 5, weakFrames = 2))
        check(d.frames(1200.0, 4) == null)
        d.reset(); check(d.frames(1201.0, 3) == null && d.frames(1201.0, 1) == Evidence.VOICE)
        val ordinary = IdleActivityDetector(); check(ordinary.frames(801.0) == Evidence.VOICE)
    }
    test("v10 weak 450 boundary needs three frames and server confirmation") {
        val d = IdleActivityDetector()
        check(d.frames(449.0, 10) == null && d.weakOnly == 0L)
        check(d.frames(450.0, 2) == null && d.weakOnly == 0L)
        check(d.frames(450.0, 1) == null && d.weakOnly == 1L && d.micWeak == 0L)
        check(d.speechStarted(true, true, 1500) == Evidence.WEAK && d.micWeak == 1L)
    }
    for (delta in listOf(1499L, 1500L, 1501L)) {
        for (serverFirst in listOf(false, true)) {
            test("v10 weak match delta=$delta serverFirst=$serverFirst") {
                val d = IdleActivityDetector()
                val result = if (serverFirst) {
                    check(d.speechStarted(true, true, 0) == null); d.frames(500.0, now = delta)
                } else {
                    d.frames(500.0); d.speechStarted(true, true, delta)
                }
                check(result == if (delta <= 1500) Evidence.WEAK else null)
                check(d.micWeak == if (delta <= 1500) 1L else 0L)
            }
        }
    }
    test("v10 sustained weak evidence refreshes its timestamp without repeating weakOnly") {
        val d = IdleActivityDetector()
        d.frames(500.0)
        for (now in 40L..4000L step 40) check(d.frames(500.0, 1, now) == null)
        check(d.weakOnly == 1L && d.windowWeakMax == 10)
        check(d.speechStarted(true, true, 5500) == Evidence.WEAK)
    }
    test("v10 ten-frame eviction and weakOnly rising edges") {
        val d = IdleActivityDetector()
        d.frames(450.0, 2); d.frames(0.0, 7); d.frames(450.0, 1)
        check(d.weakOnly == 1L && d.windowWeakMax == 3)
        d.frames(0.0, 1); d.frames(450.0, 1)
        check(d.weakOnly == 1L)
        d.frames(450.0, 1); check(d.weakOnly == 2L && d.windowWeakMax == 3)
    }
    test("v10 one server event cannot confirm repeated weak windows") {
        val d = IdleActivityDetector()
        d.frames(500.0); check(d.speechStarted(true, true, 0) == Evidence.WEAK)
        check(d.frames(500.0, now = 100) == null && d.micWeak == 1L)
    }
    test("v10 consumed weak evidence cannot combine with a second server event") {
        val d = IdleActivityDetector()
        d.frames(500.0); check(d.speechStarted(true, true, 0) == Evidence.WEAK)
        check(d.speechStarted(true, true, 100) == null && d.micWeak == 1L)
    }
    test("v10 simultaneous strong and weak is only a strong episode and consumes server time") {
        val d = IdleActivityDetector()
        d.speechStarted(true, true, 0)
        check(d.frames(2000.0) == Evidence.VOICE && d.micWeak == 0L && d.weakOnly == 0L)
        check(d.frames(500.0, now = 100) == null)
    }
    test("v10 suppressed strong fire still consumes server and weak timestamps") {
        val d = IdleActivityDetector(); d.frames(2000.0)
        d.speechStarted(true, true, 100)
        check(d.frames(2000.0, 1, 100) == Evidence.VOICE && d.micVoice == 1L)
        check(d.frames(500.0, now = 200) == null)
        check(d.speechStarted(true, true, 300) == Evidence.WEAK && d.micWeak == 0L)
        check(d.speechStarted(true, true, 400) == null)
    }
    for (strongFirst in listOf(false, true)) {
        test("v10 strong and weak share counter cooldown strongFirst=$strongFirst") {
            val d = IdleActivityDetector()
            if (strongFirst) check(d.frames(2000.0) == Evidence.VOICE) else {
                d.frames(500.0); check(d.speechStarted(true, true, 0) == Evidence.WEAK)
            }
            d.reset()
            if (strongFirst) {
                d.frames(500.0, now = 1999)
                check(d.speechStarted(true, true, 1999) == Evidence.WEAK && d.micWeak == 0L)
                check(d.speechStarted(true, true, 1999) == null) // Even suppressed fires consume evidence.
                check(d.frames(500.0, 1, 2000) == Evidence.WEAK && d.micWeak == 1L)
                check(d.speechStarted(true, true, 2000) == null)
            } else {
                check(d.frames(2000.0, now = 1999) == Evidence.VOICE && d.micVoice == 0L)
                check(d.frames(2000.0, 1, 2000) == Evidence.VOICE && d.micVoice == 1L)
            }
        }
    }
    test("v10 weakOnly excludes weak rising edges within two seconds of strong activity") {
        val d = IdleActivityDetector(); d.frames(2000.0); d.reset()
        d.frames(500.0, now = 2000); check(d.weakOnly == 0L)
        d.frames(0.0, 10, 2001); d.frames(500.0, now = 2001); check(d.weakOnly == 1L)
    }
    for (serverFirst in listOf(false, true)) {
        test("v10 ineligible frames clear both evidence timestamps serverFirst=$serverFirst") {
            val d = IdleActivityDetector()
            if (serverFirst) d.speechStarted(true, true, 0) else d.frames(500.0)
            d.frame(30000.0, true, false, 40)
            val result = if (serverFirst) d.frames(500.0, now = 80) else d.speechStarted(true, true, 80)
            check(result == null && d.micWeak == 0L && d.micMax <= 500.0)
        }
    }
    test("v10 ineligible server events are counted without becoming evidence") {
        val d = IdleActivityDetector()
        d.speechStarted(true, false, 0); check(d.frames(500.0) == null)
        check(d.serverSpeech == 1L && d.micWeak == 0L)
    }
    test("v10 route change clears streak and both timestamps while retaining diagnostics") {
        val d = IdleActivityDetector()
        d.frames(500.0); d.frame(2000.0, true, true, 0)
        val oldHist = d.histogram.sum()
        check(d.speechStarted(false, true, 40) == null && d.routeChanges == 1L)
        d.frame(0.0, false, false, 50) // Drop the server evidence on the new route too.
        check(d.frames(2000.0, 2, 80, false) == null)
        check(d.frames(2000.0, 1, 120, false) == Evidence.VOICE)
        check(d.histogram.sum() == oldHist + 3 && d.weakOnly == 1L && d.micMax == 2000.0)
        d.speechStarted(false, true, 130)
        check(d.frames(500.0, now = 140, bt = true) == null && d.routeChanges == 2L)
    }
    test("v10 first eligible frame sets route baseline without counting initialization") {
        val d = IdleActivityDetector()
        d.frame(9999.0, false, false, 0); d.speechStarted(false, true, 0)
        d.frames(500.0, bt = true)
        check(d.routeChanges == 0L && d.micWeak == 0L)
        d.frame(0.0, false, false, 40); check(d.routeChanges == 1L)
        d.frame(0.0, false, true, 80); check(d.routeChanges == 1L)
    }
    test("v10 all eight histogram boundaries and microphone maxima use eligible frames only") {
        val d = IdleActivityDetector()
        for (rms in listOf(0.0, 99.0, 100.0, 299.0, 300.0, 449.0, 450.0, 599.0,
            600.0, 799.0, 800.0, 899.0, 900.0, 1999.0, 2000.0, 3000.0)) d.frames(rms, 1)
        d.frame(30000.0, true, false, 10)
        check(d.histogram.toList() == List(8) { 2L } && d.micMax == 3000.0 && d.micMaxSilence == 3000.0)
        d.activityUpdated(); check(d.micMaxSilence == 0.0 && d.micMax == 3000.0 && d.histogram.sum() == 16L)
    }

    for (mode in listOf("pre-ready", "mute", "hold", "gate", "ending", "stop", "remote", "failed", "closing", "invalid-pcm")) {
        test("v10 driver excludes microphone and speech evidence in $mode") {
            val h = IdleDriver()
            if (mode == "pre-ready") { h.driver.initialize(h.protocol); h.engine.started.await() } else h.ready()
            when (mode) {
                "mute" -> h.driver.setMuted(true)
                "hold" -> h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", true) })
                "gate" -> h.engine.localGate = true
                "ending" -> h.driver.beginEnding(false).await()
                "stop" -> h.driver.stop()
                "remote" -> h.driver.remoteStop()
                "failed" -> h.engine.fail()
                "closing" -> h.driver.closeAudio()
            }
            h.now = 100
            repeat(4) { h.frame(2000.0, size = if (mode == "invalid-pcm") 3 else 1920) }
            h.speech()
            check(h.value("idleMicVoice") == 0L && h.value("idleMicWeak") == 0L)
            check(h.value("micMax") == 0L && h.value("idleSrvSpeech") == 1L && h.value("idleAgeMs") == 100L)
            h.driver.closeAudio()
        }
    }
    for (mode in listOf("mute", "hold", "gate")) {
        test("v10 driver $mode rejects server evidence and resets windows across transitions") {
            val h = IdleDriver(); h.ready(); h.frames(count = 2)
            when (mode) {
                "mute" -> h.driver.setMuted(true)
                "hold" -> h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", true) })
                "gate" -> h.engine.localGate = true
            }
            h.speech(); h.frame()
            when (mode) {
                "mute" -> h.driver.setMuted(false)
                "hold" -> h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", false) })
                "gate" -> h.engine.localGate = false
            }
            h.frames(); check(h.value("idleMicWeak") == 0L)
            h.speech(); check(h.value("idleMicWeak") == 1L)
            h.driver.closeAudio()
        }
    }
    for (mode in listOf("mute", "hold")) {
        test("v10 $mode transition clears server time even without an intervening capture") {
            val h = IdleDriver(); h.ready(); h.speech()
            if (mode == "mute") { h.driver.setMuted(true); h.driver.setMuted(false) } else {
                h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", true) })
                h.driver.onEvent(v6event("hatch.voice.switch_input_hold") { put("held", false) })
            }
            h.frames(); check(h.value("idleMicWeak") == 0L)
            h.driver.closeAudio()
        }
    }
    test("v10 cooldown strong activity follows each frame and clears silence maximum") {
        val h = IdleDriver(); h.ready(); h.now = 1000; h.frames(2000.0)
        h.now = 1100; h.frame(3000.0)
        check(h.value("idleMicVoice") == 1L && h.value("idleAgeMs") == 0L && h.value("micMaxSilence") == 0L)
        h.now = 1199; check(h.value("idleAgeMs") == 99L && h.value("micMax") == 3000L)
        check(h.value("idleStreakMax") == 4L && h.last() == "micVoice")
        h.driver.closeAudio()
    }
    test("v10 cooldown weak activity also renews activity and clears silence maximum") {
        val h = IdleDriver(); h.ready(); h.now = 1000; h.frames(); h.speech()
        h.now = 1100; h.frames(); h.speech()
        check(h.value("idleMicWeak") == 1L && h.value("idleAgeMs") == 0L && h.value("micMaxSilence") == 0L)
        h.now = 1200; h.speech(); check(h.value("idleAgeMs") == 100L && h.last() == "micWeak")
        h.driver.closeAudio()
    }
    test("v10 driver route diagnostic reflects final route with zero initialization count") {
        val h = IdleDriver(); h.engine.bluetooth = true; h.ready(); h.frame(0.0)
        check(h.value("routeChg") == 0L && fields(h.driver.stats())["route"] == "bt")
        h.engine.bluetooth = false; h.frame(0.0)
        check(h.value("routeChg") == 1L && fields(h.driver.stats())["route"] == "body")
        h.driver.closeAudio()
    }
    test("v10 initial stats and voice barge retain fixed activity reasons") {
        val h = IdleDriver(); check(h.last() == "init")
        h.ready(); h.engine.localGate = true; h.engine.audibleOutput = true; h.engine.queued = 40
        repeat(19) { h.now = 1000 + it * 40L; h.frame(2000.0) }
        check(h.last() == "barge" && h.value("bargeFire") == 1L && h.value("idleMicVoice") == 0L)
        check(h.value("idleAgeMs") == 0L && h.value("micMaxSilence") == 0L)
        h.driver.closeAudio()
    }
    test("v10 lifecycle diagnostics count actual activity updates and ignore duplicate turns") {
        val h = IdleDriver(); h.ready(); check(h.value("idleSrvSession") == 1L && h.last() == "session")
        h.now = 10; h.driver.onEvent(responseEvent("response.created")); check(h.last() == "resp")
        h.now = 20; h.driver.onEvent(responseEvent("response.done")); check(h.last() == "respEnd")
        h.driver.onEvent(responseEvent("response.completed"))
        check(h.value("idleSrvResp") == 1L && h.value("idleSrvRespEnd") == 2L)
        h.now = 30; h.driver.onEvent(v6turn()); check(h.last() == "turn")
        h.now = 40; h.driver.onEvent(v6turn()); check(h.value("idleAgeMs") == 10L)
        h.now = 50; h.driver.onEvent(settle()); check(h.last() == "settle")
        h.now = 60; h.driver.onEvent(settle()); check(h.value("idleAgeMs") == 10L)
        check(h.value("idleSrvTurn") == 1L && h.value("idleSrvSettle") == 1L)
        h.driver.closeAudio()
    }
    test("v10 playback counters are five-second episodes while every audible update renews") {
        val h = IdleDriver(); h.ready(); h.engine.audibleOutput = true
        for (now in listOf(0L, 4999L, 5000L, 5001L)) {
            h.now = now; h.driver.audio(v6audio(), byteArrayOf(4, 1))
            check(h.value("idleAgeMs") == 0L && h.last() == "playback")
            check(h.value("idlePlayback") == if (now < 5000) 1L else 2L)
        }
        h.driver.closeAudio()
    }
    test("v10 max idle age is evaluated at activity updates and stats including active turns") {
        val h = IdleDriver(); h.ready(); h.now = 4000; h.frame(350.0)
        check(h.value("micMaxSilence") == 350L)
        h.driver.onEvent(v6turn()); check(h.value("idleMaxAgeMs") == 4000L && h.value("micMaxSilence") == 0L)
        h.now = 9000; check(h.value("idleMaxAgeMs") == 5000L)
        h.driver.onEvent(settle()); check(h.value("idleMaxAgeMs") == 5000L && h.value("idleAgeMs") == 0L)
        h.driver.closeAudio()
    }
    test("v10 diagnostic text contains only fixed labels numeric values and fixed enums") {
        val h = IdleDriver(); h.ready(); h.frames(); h.speech()
        h.driver.onEvent(v6event("conversation.item.input_audio_transcription.completed") { put("transcript", "private-transcript") })
        val stats = fields(h.driver.stats())
        val labels = listOf("idleMicVoice", "idleMicWeak", "idleWeakOnly", "idlePlayback", "idleSrvSession", "idleSrvSpeech",
            "idleSrvResp", "idleSrvRespEnd", "idleSrvTurn", "idleSrvSettle", "idleAgeMs", "idleMaxAgeMs", "micMax",
            "micMaxSilence", "idleStreakMax", "idleWinWeakMax", "routeChg")
        check(labels.all { stats.getValue(it).matches(Regex("[0-9]+")) })
        check(stats.getValue("micHist").matches(Regex("[0-9]+(-[0-9]+){7}")))
        check(stats.getValue("idleLast") == "micWeak" && stats.getValue("route") == "body")
        check("private-" !in h.driver.stats() && h.events.none { "private-" in it })
        h.driver.closeAudio()
    }
    test("v10 real default constructor retains thirty minutes and sets idle to 180000") {
        val call = VoiceCallSession(MusePairingRecord("synthetic", "synthetic", "synthetic"),
            MuseHttp { error("unused") }, LinkSocketFactory { _, _ -> error("unused") }, "0.10", V6Engine())
        val driver = VoiceCallSession::class.java.getDeclaredField("driver").apply { isAccessible = true }.get(call)
        check(VoiceCallDriver::class.java.getDeclaredField("idleMs").apply { isAccessible = true }.getLong(driver) == 180_000L)
        val probe = VoiceCallSession::class.java.getDeclaredField("probe").apply { isAccessible = true }.get(call)
        val timings = VoiceAdmissionProbe::class.java.getDeclaredField("timings").apply { isAccessible = true }.get(probe) as VoiceAdmissionProbe.Timings
        check(timings.bodyMs == 1_800_000L)
    }
    for (mode in listOf("quiet", "mute", "hold")) {
        test("v10 179999 to 180000 idle boundary in $mode and final timeout stats") {
            virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
                if (mode == "mute") f.call.setMuted(true)
                if (mode == "hold") { f.send(v6event("hatch.voice.switch_input_hold") { put("held", true) }); clock.advanceBy(0) }
                clock.advanceBy(179_999); check(!result.isCompleted && f.ends.isEmpty())
                clock.advanceBy(1); check(result.await().reason == "IDLE_TIMEOUT" && clock.now == 180_000L)
                check(f.engine.endCues == 1 && metric(f.call.stats(), "idleMaxAgeMs") >= 180_000)
                val finalStats = f.events.single { it.startsWith("Voice audio metrics:") }
                check(metric(finalStats, "idleMaxAgeMs") >= 180_000 && fields(finalStats)["route"] == "body")
                check(f.events.single { it.startsWith("Voice idle:") } ==
                    "Voice idle: last=session ageMs=180000 micVoice=0 micWeak=0 speech=0 maxAgeMs=180000")
            }
        }
    }
    for (mode in listOf("room350", "server-only", "single500", "single2000", "double2000")) {
        test("v10 synthetic environment $mode cannot keep the call alive") {
            virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
                repeat(179) {
                    clock.advanceBy(1000)
                    when (mode) {
                        "server-only" -> { f.send(v6speech()); clock.advanceBy(0) }
                        else -> {
                            f.engine.rawRms = when (mode) { "room350" -> 350.0; "single500" -> 500.0; else -> 2000.0 }
                            repeat(if (mode == "double2000") 2 else 1) { f.engine.capture(ByteArray(1920), false) }
                            f.engine.rawRms = 0.0
                            // Flush the 10-frame evidence window between isolated transients.
                            repeat(10) { f.engine.capture(ByteArray(1920), false) }
                        }
                    }
                }
                clock.advanceBy(1000); check(result.await().reason == "IDLE_TIMEOUT")
                check(metric(f.call.stats(), "idleMicVoice") == 0L && metric(f.call.stats(), "idleMicWeak") == 0L)
            }
        }
    }
    for (mode in listOf("normal", "soft")) {
        test("v10 $mode voice near deadline renews beyond original 195 seconds") {
            virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
                clock.advanceBy(165_000); f.engine.rawRms = if (mode == "normal") 2000.0 else 500.0
                repeat(3) { f.engine.capture(ByteArray(1920), false) }
                if (mode == "soft") { f.send(v6speech()); clock.advanceBy(0) }
                check(metric(f.call.stats(), if (mode == "normal") "idleMicVoice" else "idleMicWeak") == 1L)
                clock.advanceBy(30_000); check(!result.isCompleted && clock.now == 195_000L)
                clock.advanceBy(149_999); check(!result.isCompleted)
                clock.advanceBy(1); check(result.await().reason == "IDLE_TIMEOUT" && clock.now == 345_000L)
            }
        }
    }
    for (source in listOf("response.done", "response.completed", "turn_settled", "audible")) {
        test("v10 $source retains full idle reset") {
            virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
                if (source == "turn_settled") { f.send(v6turn()); clock.advanceBy(0) }
                clock.advanceBy(165_000)
                when (source) {
                    "turn_settled" -> f.send(settle())
                    "audible" -> { f.engine.audibleOutput = true; f.send(v6audio()) }
                    else -> f.send(responseEvent(source))
                }
                clock.advanceBy(0)
                if (source == "audible") { clock.advanceBy(20); f.engine.audibleOutput = false }
                clock.advanceBy(30_000); check(!result.isCompleted)
                f.call.stop(); clock.advanceBy(20); check(result.await().reason == "MANUAL_STOP")
            }
        }
    }
    test("v10 RMS350 does not extend the 180 second idle clock") {
        virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
            f.send(v6turn()); f.send(settle()); clock.advanceBy(0)
            f.engine.rawRms = 350.0
            repeat(179) { clock.advanceBy(1000); f.engine.capture(ByteArray(1920), false) }
            clock.advanceBy(1000); check(result.await().reason == "IDLE_TIMEOUT")
            check(metric(f.call.stats(), "micMaxSilence") == 350L && metric(f.call.stats(), "idleMicVoice") == 0L)
        }
    }
    test("v10 twenty-millisecond audible loop renews activity with five-second episode counts") {
        virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
            f.engine.audibleOutput = true
            clock.advanceBy(20); check(metric(f.call.stats(), "idlePlayback") == 1L)
            clock.advanceBy(4999); check(metric(f.call.stats(), "idlePlayback") == 1L)
            clock.advanceBy(1); check(metric(f.call.stats(), "idlePlayback") == 2L)
            check(metric(f.call.stats(), "idleAgeMs") == 0L && fields(f.call.stats())["idleLast"] == "playback")
            f.engine.audibleOutput = false; f.call.stop(); clock.advanceBy(20)
            check(result.await().reason == "MANUAL_STOP")
        }
    }
    // v0.11: obsolete THINK RMS300 / interval / cutoff cases removed; idle detector boundaries above are unchanged.
    test("v10 manual ending also emits final sanitized diagnostic stats") {
        virtualCall(idleMs = 180_000, bodyMs = 1_800_000) { f, clock, result ->
            f.engine.bluetooth = true; f.engine.rawRms = 350.0; f.engine.capture(ByteArray(1920), false)
            clock.advanceBy(1234); f.call.stop(); clock.advanceBy(6)
            check(result.await().reason == "MANUAL_STOP")
            val stats = f.events.single { it.startsWith("Voice audio metrics:") }
            check(fields(stats)["route"] == "bt" && metric(stats, "idleMaxAgeMs") >= 1234)
            check(metric(stats, "micMax") == 350L && metric(stats, "routeChg") == 0L && "private-" !in stats)
            check(f.events.none { it.startsWith("Voice idle:") })
        }
    }
}

fun main() = runBlocking { v10Checks(); println("PASS: v0.10 synthetic idle checks complete.") }
