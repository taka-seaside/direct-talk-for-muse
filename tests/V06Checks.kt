// SPDX-License-Identifier: Apache-2.0
// All PCM and peer identities below are synthetic. Never uses a real audio device or service.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun v6event(type: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("type", type); fields() }
internal fun v6wire(e: JsonObject) = (MuseJson.sorted(e) + "\n").encodeToByteArray()
internal fun v6speech(item: String = "private-item") = v6event("input_audio_buffer.speech_started") { put("item_id", item) }
internal fun v6turn(item: String = "private-item", submission: String = "private-message") = v6event("hatch.voice.turn_started") {
    put("item_id", item); put("submission_message_id", submission)
}
internal fun v6audio(id: String? = "private-provider", bytes: ByteArray = byteArrayOf(4, 1)) = v6event("continuous_audio_video.delta") {
    id?.let { put("response_id", it) }
    put("audio_delta", buildJsonObject { put("audio_frames", Base64.getEncoder().encodeToString(bytes)) })
}
internal class V6Engine : VoiceAudioEngine {
    @Volatile var capture: (ByteArray, Boolean) -> Unit = { _, _ -> }
    @Volatile var fail: () -> Unit = {}
    @Volatile var localGate = false
    @Volatile var rawRms = 0.0
    @Volatile var playRms = 0.0
    @Volatile var bluetooth = false
    @Volatile var audibleOutput = false
    @Volatile var queued = 0L
    @Volatile var closes = 0
    @Volatile var flushes = 0
    @Volatile var ducked = false
    @Volatile var duckFailure = false
    val duckChanges = CopyOnWriteArrayList<Boolean>()
    @Volatile var beeps = 0
    @Volatile var endCues = 0
    @Volatile var endFailure = false
    @Volatile var endThread = ""
    var endGate: CountDownLatch? = null
    val order = CopyOnWriteArrayList<String>()
    var startFailure = false
    var closeGate: CountDownLatch? = null
    var startGate: CountDownLatch? = null
    val inputs = CopyOnWriteArrayList<ByteArray>()
    val started = CompletableDeferred<Unit>()
    val beepReady = CompletableDeferred<Unit>()
    override fun start(onPcm: (ByteArray, Boolean) -> Unit, onFailure: () -> Unit) {
        capture = onPcm; fail = onFailure; started.complete(Unit)
        startGate?.await()
        if (startFailure) throw IllegalStateException("private-audio-error")
    }
    override fun startCue() { beeps++; beepReady.complete(Unit) }
    override fun endCue() {
        endCues++; endThread = Thread.currentThread().name; order.add("end")
        if (endFailure) throw IllegalStateException("synthetic cue failure")
        endGate?.await(); order.add("endComplete")
    }
    override fun receive(pcm: ByteArray) { inputs.add(pcm.copyOf()) }
    override fun flush() { order.add("flush"); flushes++; queued = 0; localGate = false; audibleOutput = false }
    override fun duckPlayback(value: Boolean) {
        if (duckFailure) throw IllegalStateException("synthetic gain failure")
        ducked = value; duckChanges.add(value)
    }
    override fun muted(value: Boolean) { }
    override fun localGated() = localGate
    override fun rms() = rawRms
    override fun playbackRms() = playRms
    override fun bluetoothRoute() = bluetooth
    override fun audible() = audibleOutput
    override fun queuedMs() = queued
    override fun diagnostics() = "route=0 rate=24000 rms=${rawRms.toInt()}"
    override fun close() { order.add("close"); closes++; closeGate?.await() }
}
internal class V6Fixture(
    val scope: CoroutineScope,
    val engine: V6Engine = V6Engine(),
    val idleMs: Long = 15_000,
    val bodyMs: Long = 45_000,
    val status: Int = 200,
    val sendReady: Boolean = true,
    val fetchBlock: Boolean = false,
    val epoch: () -> Long = { 456789000L },
    val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
    val ackOk: Boolean = true,
    val ackDelayMs: Long = 0,
    val scenario: suspend V6Fixture.() -> Unit = {},
) {
    val events = CopyOnWriteArrayList<String>()
    val received = CopyOnWriteArrayList<JsonObject>()
    val ends = CopyOnWriteArrayList<JsonObject>()
    val firstAppend = CompletableDeferred<Unit>()
    val fetched = CompletableDeferred<Unit>()
    var opens = 0
    lateinit var peer: FakeMuseVm
    lateinit var start: JsonObject
    var sid = -1L
    val call = VoiceCallSession(MusePairingRecord("private-device", "private-access", "private-refresh"),
        MuseHttp {
            fetched.complete(Unit)
            if (fetchBlock) awaitCancellation()
            HttpReply(200, """{"vm_list":[{"vm_id":"private-vm","vm_ws_url":"wss://synthetic.invalid/","vm_auth_token":"private-token","default":true}]}""".encodeToByteArray()) },
        LinkSocketFactory { _, _ ->
            opens++
            peer = FakeMuseVm(scope)
            val serving = scope.launch { serve() }
            scope.launch { peer.gone.await(); serving.cancel() }
            peer.socket
        }, "0.6", engine, onEvent = events::add,
        timings = VoiceAdmissionProbe.Timings(bodyMs = bodyMs, readyMs = 10_000, cleanupMs = 10_000, endMs = 8_000, drainMs = 2_000, handshakeMs = 10_000),
        idleMs = idleMs, epochMs = epoch, monotonicMs = monotonic)
    private suspend fun serve() = coroutineScope {
        val request = peer.requests.receive(); sid = request.streamId
        start = MuseJson.parseObject(peer.bodies.receive().chunk.data)!!
        peer.bodies.receive() // capability offer
        launch {
            for (body in peer.bodies) {
                if (body.chunk.endBody) { peer.body(sid, ByteArray(0), true); break }
                val e = MuseJson.parseObject(body.chunk.data)!!
                received.add(e)
                if (e.string("type") == "input_audio_buffer.append") firstAppend.complete(Unit)
            }
        }
        launch {
            for (request in peer.requests) {
                check(request.request.path == "/voice/end-call")
                ends.add(MuseJson.parseObject(request.request.body)!!)
                if (ackDelayMs > 0) delay(ackDelayMs)
                peer.respond(request.streamId, body = """{"ok":$ackOk,"result":{"ok":$ackOk}}""".encodeToByteArray(), endBody = true)
            }
        }
        peer.respond(sid, status, if (status == 200 && sendReady) v6wire(v6event("hatch.voice.session") {
            put("call_id", start.string("call_id")!!); put("session_id", "private-session"); put("thread_id", "private-thread")
        }) else ByteArray(0))
        launch { scenario() }
        peer.gone.await()
        currentCoroutineContext().cancelChildren()
    }
    suspend fun send(e: JsonObject) = peer.body(sid, v6wire(e))
    suspend fun readyAudio() { engine.beepReady.await() }
    suspend fun result(): VoiceAdmissionProbe.Result {
        val result = call.run()
        if (::peer.isInitialized) peer.gone.await()
        val forbidden = listOf("private-device", "private-access", "private-refresh", "private-vm", "private-token", "private-session", "private-thread", "private-provider", "private-item", "private-message", "private-control", "private-transcript", "private-error", "private-unknown", "private-audio-error") +
            if (::start.isInitialized) listOf(start.string("call_id")!!) else emptyList()
        check(events.none { line -> forbidden.any { it in line } })
        return result
    }
}

internal suspend fun awaitState(condition: () -> Boolean) {
    withTimeout(10_000) { while (!condition()) delay(2) }
}

/** Run the actual call and peer on virtual time. Wait at time zero for the real
 * init worker, so host scheduling cannot consume an idle/overall deadline. */
internal suspend fun CoroutineScope.virtualCall(
    idleMs: Long,
    bodyMs: Long = 45_000,
    engine: V6Engine = V6Engine(),
    blockedPreparation: Boolean = false,
    block: suspend (V6Fixture, VoiceTestClock, Deferred<VoiceAdmissionProbe.Result>) -> Unit,
) {
    val clock = VoiceTestClock()
    val virtual = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]) + clock)
    try {
        val f = V6Fixture(virtual, engine, idleMs, bodyMs, monotonic = { clock.now })
        val actual = virtual.async { f.result() }
        // END runs on a real resource worker. Pump only pending tasks at the same
        // virtual instant while waiting for that worker; do not move deadlines.
        val result = object : Deferred<VoiceAdmissionProbe.Result> by actual {
            override suspend fun await(): VoiceAdmissionProbe.Result {
                awaitState { clock.advanceBy(0); actual.isCompleted }
                return actual.await()
            }
        }
        awaitState {
            clock.advanceBy(0)
            if (blockedPreparation) engine.started.isCompleted && f.events.any { it.startsWith("Voice ready: PASS") }
            else f.events.any { it.startsWith("Voice audio: ready") }
        }
        check(clock.now == 0L && !result.isCompleted)
        block(f, clock, result)
        check(result.isCompleted) { "virtual call did not finish" }
        check(result.await().endCall && f.ends.size == 1)
    } finally {
        virtual.cancel()
        clock.advanceBy(10_000)
    }
}

internal suspend fun v06Checks() {
    test("v06 capture copies frames, bounded queue drops oldest without blocking capture") {
        val queue = VoiceUplink(); queue.ready()
        val pcm = ByteArray(1920) { 7 }
        check(queue.capture(pcm, false)); pcm.fill(0)
        check(queue.poll()!!.pcm.all { it == 7.toByte() })
        repeat(36) { index -> queue.capture(ByteArray(1920) { index.toByte() }, false) }
        check(queue.count() == 32 && queue.overflowDrops == 4L)
        check(queue.poll()!!.pcm[0] == 4.toByte())
    }
    test("v06 compound readiness hold mute local gate priority and epoch invalidation") {
        val q = VoiceUplink(); val pcm = ByteArray(1920) { 8 }
        q.hold(true); q.mute(true); check(!q.capture(pcm, true) && q.preReadyDrops == 1L)
        q.ready(); check(!q.capture(pcm, true) && q.holdDrops == 1L)
        q.hold(false); check(q.capture(pcm, true)); check(q.poll()!!.pcm.all { it == 0.toByte() })
        q.mute(false); check(!q.capture(pcm, true) && q.gateDrops == 1L)
        check(q.capture(pcm, false)); val old = q.poll()!!
        q.hold(true); q.hold(false); check(!q.current(old, false))
        check(q.capture(pcm, false)); val oldGate = q.poll()!!
        q.gate(true); q.gate(false); check(!q.current(oldGate, false))
        check(q.capture(pcm, false)); q.mute(true); check(q.count() == 0)
        check(!q.capture(ByteArray(4), false) && q.invalidFrames == 1L)
    }
    test("v06 reply gate fences providers and absent lineage, holds then confirms matching turn") {
        val g = ReplyGate()
        check(g.audio(v6audio("old")) == ReplyGate.Verdict.PLAY)
        g.event(v6speech()); check(g.takeFlush() == (true to true))
        check(g.audio(v6audio("old")) == ReplyGate.Verdict.DROP)
        check(g.audio(v6audio(null)) == ReplyGate.Verdict.DROP)
        check(g.audio(v6audio("reply")) == ReplyGate.Verdict.HOLD)
        g.event(v6turn()); check(g.confirmed && g.audio(v6audio("reply")) == ReplyGate.Verdict.PLAY)
        check(g.audio(v6audio("continuation")) == ReplyGate.Verdict.PLAY)
        check(g.audio(v6audio("reply")) == ReplyGate.Verdict.DROP)
    }
    test("v06 reply gate delayed speech cannot reselect older caller; suppression is scoped") {
        val g = ReplyGate(); g.event(v6speech("one")); g.takeFlush()
        g.event(v6speech("two")); g.takeFlush()
        g.event(v6speech("one")); check(g.takeFlush() == (false to false))
        g.event(v6event("hatch.voice.input_suppressed") { put("item_id", "one") })
        check(g.holding)
        g.event(v6event("hatch.voice.input_suppressed") { put("item_id", "two") })
        check(!g.holding && g.takeFlush() == (true to true))
    }
    test("v06 reply gate foreign turn drops waiting and prevents unidentified local barge cancel") {
        val g = ReplyGate(); g.event(v6speech()); check(g.audio(v6audio()) == ReplyGate.Verdict.HOLD)
        g.event(v6turn("other")); check(!g.holding && g.takeFlush().second)
        check(g.audio(v6audio()) == ReplyGate.Verdict.DROP)
        g.interrupt(); check(g.openResponse == null && g.words() == ReplyGate.Verdict.DROP)
    }
    test("v06 reply words groups and response lifecycle follow official gate") {
        val g = ReplyGate(); g.event(v6speech()); g.takeFlush()
        check(g.words() == ReplyGate.Verdict.DROP)
        g.event(v6event("response.created") { put("response", buildJsonObject { put("id", "mapper") }) })
        check(g.openResponse == "mapper" && g.words() == ReplyGate.Verdict.HOLD)
        g.audio(v6audio("one")); check(g.words() == ReplyGate.Verdict.HOLD)
        g.event(v6turn()); check(g.words() == ReplyGate.Verdict.PLAY)
        g.event(v6event("response.done") { put("response", buildJsonObject { put("id", "different") }) })
        check(g.openResponse == "mapper")
        g.event(v6event("response.completed") { put("response", buildJsonObject { put("id", "mapper") }) })
        check(g.openResponse == null)
    }
    test("v06 reply identity bounds and unicode validation") {
        check(ReplyGate.identifier("é".repeat(64)) != null)
        check(ReplyGate.identifier("é".repeat(65)) == null)
        check(ReplyGate.identifier("\uD83D\uDE00") != null)
        check(ReplyGate.identifier("\uD800") == null && ReplyGate.identifier("a\u0000b") == null)
        val g = ReplyGate(); repeat(128) { g.audio(v6audio("source$it")) }
        var rejected = false
        try { g.audio(v6audio("excess")) } catch (_: VoiceProtocolException) { rejected = true }
        check(rejected)
    }
    test("v06 reply held PCM 5s bound, replacement flush, even chunk splitting") {
        val engine = V6Engine(); val driver = VoiceCallDriver(engine, {}, 45000, { 0 }, { 0 })
        driver.onEvent(v6speech())
        driver.audio(v6audio(), ByteArray(192000) { 1 }); driver.audio(v6audio(), ByteArray(48000))
        check(engine.inputs.isEmpty())
        driver.onEvent(v6turn())
        check(engine.inputs.sumOf { it.size } == 240000 && engine.inputs.all { it.size <= 1920 && it.size % 2 == 0 })
        driver.onEvent(v6speech("next")); driver.audio(v6audio("next-provider"), ByteArray(240000) { 1 })
        var failed = false
        try { driver.audio(v6audio("next-provider"), ByteArray(2)) } catch (_: VoiceProtocolException) { failed = true }
        check(failed)
        driver.onEvent(v6turn("foreign", "different")); driver.onEvent(v6turn("next", "next-message"))
        check(engine.inputs.sumOf { it.size } == 240000)
    }
    test("v06 protocol rejects odd PCM before handing data to replaceable engine") {
        val engine = V6Engine(); val driver = VoiceCallDriver(engine, {}, 45000, { 0 }, { 0 })
        val protocol = VoiceProtocol("call", { 0 }, driver)
        protocol.frame(MuseServiceFrame(1, MuseServiceFrame.Payload.Response(MuseApplicationResponse(200, body = v6wire(v6event("hatch.voice.session") {
            put("call_id", "call"); put("session_id", "session")
        })))))
        var failed = false
        try { protocol.frame(MuseServiceFrame(1, MuseServiceFrame.Payload.Body(MuseBodyChunk(v6wire(v6audio(bytes = ByteArray(3))), false)))) }
        catch (e: VoiceProtocolException) { failed = e.reason == VoiceFailure.AUDIO_FORMAT }
        check(failed && engine.inputs.isEmpty())
    }
    test("v06 fake peer carries raw PCM, mute silence, Unix send timestamp and one end ACK") {
        val f = V6Fixture(this, scenario = {
            readyAudio()
            val pcm = ByteArray(1920) { 5 }; engine.capture(pcm, false); pcm.fill(0)
            firstAppend.await()
            call.setMuted(true); engine.capture(ByteArray(1920) { 9 }, true)
            awaitState { received.count { it.string("type") == "input_audio_buffer.append" } == 2 }
            call.stop()
        })
        val result = f.result()
        check(result.admission && result.endCall && result.reason == "MANUAL_STOP" && f.ends.size == 1) { "result=$result endCount=${f.ends.size} events=${f.events.joinToString(";")}" }
        val frames = f.received.filter { it.string("type") == "input_audio_buffer.append" }
        check(Base64.getDecoder().decode(frames[0].string("audio")).all { it == 5.toByte() })
        check(Base64.getDecoder().decode(frames[1].string("audio")).all { it == 0.toByte() })
        check(frames.all { it.number("send_timestamp_ms") == 456789000.0 })
    }
    test("v06 fake peer lower PCM passes reply gate, speech flush fences old provider, held released") {
        val f = V6Fixture(this, scenario = {
            readyAudio(); send(v6audio("old")); awaitState { engine.inputs.size == 1 }
            send(v6speech()); send(v6audio("old")); send(v6audio("new"))
            awaitState { "downCount=3 " in call.stats() }
            check(engine.inputs.size == 1 && engine.flushes > 0)
            send(v6turn()); awaitState { engine.inputs.size == 2 }
            send(v6event("response.output_audio_transcript.done") { put("transcript", "private-transcript") })
            send(v6event("error") { put("error", buildJsonObject { put("code", "advisory"); put("message", "private-error") }) })
            send(v6event("private-unknown")); send(v6audio("new"))
            awaitState { "downCount=4 " in call.stats() }
            call.stop()
        })
        check(f.result().let { it.admission && it.endCall })
    }
    test("v06 early local interrupt reserves cancel for the late mapper response") {
        val f = V6Fixture(this, scenario = {
            readyAudio(); call.interrupt()
            check(received.none { it.string("type") == "response.cancel" })
            send(v6event("response.created") { put("response", buildJsonObject { put("id", "private-provider") }) })
            send(v6audio())
            awaitState { received.any { it.string("type") == "response.cancel" } }
            check(engine.inputs.isEmpty())
            call.interrupt()
            check(received.single().string("response_id") == "private-provider")
            call.stop()
        })
        check(f.result().endCall)
    }
    test("v06 idle expiry is normal completion with end-call ACK") {
        virtualCall(idleMs = 50) { _, clock, result ->
            clock.advanceBy(49); check(!result.isCompleted)
            clock.advanceBy(11)
            check(result.await().let { it.admission && it.reason == "IDLE_TIMEOUT" })
        }
    }
    test("v06 active caller work suspends idle; settlement restarts full idle window") {
        virtualCall(idleMs = 60) { f, clock, result ->
            f.send(v6turn()); clock.advanceBy(200); check(!result.isCompleted && f.ends.isEmpty())
            f.send(v6event("response.done") { put("response", buildJsonObject { put("id", "private-provider") }) })
            clock.advanceBy(100); check(!result.isCompleted && f.ends.isEmpty())
            f.send(v6event("hatch.voice.turn_settled") { put("response_message_id", "private-message") })
            clock.advanceBy(59); check(!result.isCompleted && f.ends.isEmpty())
            clock.advanceBy(1)
            check(result.await().reason == "IDLE_TIMEOUT")
        }
    }
    test("v06 overall expiry normally ends call while active turn suspends idle") {
        virtualCall(idleMs = 50, bodyMs = 200) { f, clock, result ->
            f.send(v6turn()); clock.advanceBy(199); check(!result.isCompleted)
            clock.advanceBy(1)
            check(result.await().let { it.admission && it.reason == "OVERALL_TIMEOUT" })
        }
    }
    test("v06 remote stop drains output and stops uplink before end-call") {
        virtualCall(idleMs = 500) { f, clock, result ->
            f.engine.queued = 90; f.engine.localGate = true
            f.send(v6event("conversation.item.added") { put("item", buildJsonObject {
                put("type", "session_control"); put("name", "stop"); put("call_id", "private-control")
            }) })
            clock.advanceBy(40); check(f.ends.isEmpty())
            f.call.setMuted(true); f.engine.capture(ByteArray(1920), false)
            clock.advanceBy(20); check(f.received.isEmpty())
            f.engine.queued = 0; f.engine.localGate = false
            clock.advanceBy(20)
            check(result.await().let { it.admission && it.reason == "REMOTE_STOP" })
        }
    }
    test("v06 manual stop interrupts remote drain without waiting playback ceiling") {
        virtualCall(idleMs = 500) { f, clock, result ->
            f.engine.queued = 5000; f.engine.localGate = true
            f.send(v6event("conversation.item.added") { put("item", buildJsonObject {
                put("type", "session_control"); put("name", "stop"); put("call_id", "private-control")
            }) })
            clock.advanceBy(40); check(f.ends.isEmpty())
            f.call.stop(); clock.advanceBy(20)
            check(result.await().let { it.admission && it.reason == "MANUAL_STOP" })
        }
    }
    test("v06 blocking audio close cannot delay end ACK and close is idempotent") {
        val gate = CountDownLatch(1); val e = V6Engine().apply { closeGate = gate }
        try {
            val f = V6Fixture(this, engine = e, scenario = { readyAudio(); call.stop() })
            check(f.result().endCall && !f.call.audioClosed)
            f.call.close(); f.call.close(); check(e.closes <= 1)
            gate.countDown()
            withTimeout(10_000) { while (!f.call.audioClosed) delay(2) }
            check(e.closes == 1)
        } finally { gate.countDown() }
    }
    test("v06 failed admission closes initialized audio without waiting init join") {
        val gate = CountDownLatch(1); val e = V6Engine().apply { startGate = gate }
        try {
            val f = V6Fixture(this, engine = e, status = 403)
            check(f.result().let { !it.admission && it.endCall })
            withTimeout(10_000) { while (!f.call.audioClosed) delay(2) }
            check(e.closes == 1)
        } finally { gate.countDown() }
    }
    test("v06 manual stop during fetch cancels pending work without later socket open") {
        val f = V6Fixture(this, fetchBlock = true)
        val result = async { f.result() }
        f.fetched.await(); f.call.stop()
        check(withTimeout(10_000) { result.await() }.reason == "CANCELLED" && f.opens == 0)
    }
    test("v06 forced close during fetch cancels pending work without later socket open") {
        val f = V6Fixture(this, fetchBlock = true)
        val result = async { f.result() }
        f.fetched.await(); f.call.close()
        check(withTimeout(10_000) { result.await() }.reason == "TRANSPORT_CLOSED" && f.opens == 0)
    }
    test("v06 manual stop during readiness immediately attempts end ACK") {
        val f = V6Fixture(this, sendReady = false, scenario = { delay(25); call.stop() })
        check(withTimeout(20_000) { f.result() }.let { !it.admission && it.endCall && it.reason == "CANCELLED" })
    }
    test("v06 manual stop during blocked engine start does not postpone end ACK") {
        val gate = CountDownLatch(1); val engine = V6Engine().apply { startGate = gate }
        try {
            val f = V6Fixture(this, engine = engine, scenario = { engine.started.await(); delay(25); call.stop() })
            check(withTimeout(20_000) { f.result() }.let { !it.admission && it.endCall && it.reason == "CANCELLED" })
        } finally { gate.countDown() }
    }
    test("v06 eligible RMS speech resets idle and gated or muted RMS does not") {
        virtualCall(idleMs = 70) { f, clock, result ->
            f.engine.rawRms = 2000.0
            clock.advanceBy(30); repeat(4) { f.engine.capture(ByteArray(1920) { 4 }, false) }
            clock.advanceBy(40); check(f.ends.isEmpty())
            f.call.setMuted(true)
            repeat(2) { f.engine.capture(ByteArray(1920), true); clock.advanceBy(15) }
            check(result.await().reason == "IDLE_TIMEOUT")
        }
    }
    test("v06 post-ready initial silent keepalives do not activate playback or renew idle") {
        virtualCall(idleMs = 80) { f, clock, result ->
            repeat(6) { f.send(v6audio(bytes = ByteArray(1920))); clock.advanceBy(12) }
            check(!result.isCompleted)
            clock.advanceBy(8)
            check(result.await().reason == "IDLE_TIMEOUT" && f.engine.inputs.isEmpty())
        }
    }
    test("v06 initialization failure closes audio and any admitted session symmetrically") {
        val engine = V6Engine().apply { startFailure = true }
        val f = V6Fixture(this, engine = engine)
        check(f.result().let { !it.admission && it.reason == "AUDIO_INIT" })
        withTimeout(10_000) { while (!f.call.audioClosed) delay(2) }
        check(engine.closes == 1 && f.ends.size <= 1)
    }
    test("v06 remote stop during blocked audio preparation ends without waiting HAL init") {
        val gate = CountDownLatch(1); val engine = V6Engine().apply { startGate = gate }
        try {
            val f = V6Fixture(this, engine = engine, scenario = {
                engine.started.await(); delay(25)
                send(v6event("conversation.item.added") { put("item", buildJsonObject {
                    put("type", "session_control"); put("name", "stop"); put("call_id", "private-control")
                }) })
            })
            check(withTimeout(20_000) { f.result() }.let { it.admission && it.endCall && it.reason == "REMOTE_STOP" })
        } finally { gate.countDown() }
    }
    test("v06 normal link observation records late loss for two20s ping intervals") {
        var now = 0L
        val within = VoiceLinkObservation { now }
        within.begin(true); within.finish(); now = 40000; within.connection(false)
        check(within.label().startsWith("FAIL"))
        within.connection(true); check(within.label().startsWith("競合"))
        now = 0
        val outside = VoiceLinkObservation { now }
        outside.begin(true); outside.finish(); now = 40001; outside.connection(false)
        check(outside.label().startsWith("PASS"))
    }
    test("v06 normal maintenance defers fetch and refresh during active-call gates then resumes") {
        val firstEntered = CompletableDeferred<Unit>(); val secondEntered = CompletableDeferred<Unit>()
        val fetchAllowed = CompletableDeferred<Unit>(); val refreshAllowed = CompletableDeferred<Unit>()
        val methods = mutableListOf<String>()
        var checks = 0
        val connection = GadgetConnection(MusePairingRecord("private-device", "private-access", "private-refresh"),
            MuseHttp { request ->
                methods.add(request.method)
                HttpReply(401, ByteArray(0))
            }, LinkSocketFactory { _, _ -> error("unexpected socket") }, "0.6", { _, _ -> JsonObject(emptyMap()) },
            awaitMaintenance = {
                when (++checks) {
                    1 -> { firstEntered.complete(Unit); fetchAllowed.await() }
                    2 -> { secondEntered.complete(Unit); refreshAllowed.await() }
                }
            })
        val result = async { connection.run() }
        firstEntered.await(); check(methods.isEmpty())
        fetchAllowed.complete(Unit); secondEntered.await(); check(methods == listOf("GET"))
        refreshAllowed.complete(Unit)
        check(result.await() == LinkEnd.PAIR_AGAIN && methods == listOf("GET", "POST"))
    }
    test("v06 cancelled Service scope still enters reserved task cleanup") {
        val cancelled = Job().apply { cancel() }
        val service = CoroutineScope(cancelled + Dispatchers.Unconfined)
        val owner = VoiceTaskOwner()
        var entered = false; var cleaned = false
        check(owner.start(service, paired = true, pairing = false) {
            try { entered = true; awaitCancellation() }
            finally { cleaned = true }
        })
        owner.job!!.join()
        check(entered && cleaned && !owner.busy)
    }
    test("v06 readiness idle deadline expires during blocked audio preparation with end ACK") {
        val gate = CountDownLatch(1); val engine = V6Engine().apply { startGate = gate }
        try {
            virtualCall(idleMs = 60, engine = engine, blockedPreparation = true) { f, clock, result ->
                clock.advanceBy(59); check(!result.isCompleted)
                clock.advanceBy(1)
                check(result.await().let { it.admission && it.reason == "IDLE_TIMEOUT" })
                check(engine.beeps == 0 && f.received.isEmpty())
            }
        } finally { gate.countDown() }
    }
    test("v06 audio failure after admission uses same end-call cleanup") {
        val f = V6Fixture(this, scenario = { readyAudio(); engine.fail() })
        check(f.result().let { !it.admission && it.endCall && it.reason == "AUDIO_INIT" } && f.ends.size == 1)
    }
}

fun main() = runBlocking { v06Checks(); println("PASS: v0.6 synthetic audio checks complete.") }
