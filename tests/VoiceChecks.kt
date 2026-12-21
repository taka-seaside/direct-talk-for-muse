// SPDX-License-Identifier: Apache-2.0
// Synthetic peers only; no real network, credentials, devices or recorded audio.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*

private val voiceRecord = MusePairingRecord("synthetic-device-private", "synthetic-access-private", "synthetic-refresh-private")
private const val VMS = """{"vm_list":[{"vm_id":"synthetic-vm-private","vm_ws_url":"wss://synthetic.invalid/","vm_auth_token":"synthetic-vm-token-private","default":true}]}"""
private const val ACK = """{"ok":true,"result":{"ok":true}}"""
private fun line(value: String) = (value + "\n").encodeToByteArray()
private fun event(type: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("type", type); fields() }
private fun bytes(e: JsonObject) = line(MuseJson.sorted(e))
private fun held(value: Boolean) = event("hatch.voice.switch_input_hold") { put("held", value) }
private fun err(code: String) = event("error") { put("error", buildJsonObject { put("code", code); put("message", "synthetic-error-private") }) }
private fun stop() = event("conversation.item.added") { put("item", buildJsonObject {
    put("type", "session_control"); put("name", " STOP "); put("call_id", "different-control-private")
}) }
private fun audio(pcm: ByteArray, rate: Int = 24000, channels: Int = 1) = event("continuous_audio_video.delta") {
    put("audio_delta", buildJsonObject {
        put("format", buildJsonObject { put("type", "audio/pcm"); put("rate", rate) })
        put("num_channels", channels); put("audio_frames", Base64.getEncoder().encodeToString(pcm))
    })
}
// Generous real-time budgets for integration work under VM load. Exact production
// deadlines are checked below with VoiceTestClock, independently of host speed.
private fun fast() = VoiceAdmissionProbe.Timings(fetchMs = 10_000, bodyMs = 30_000, readyMs = 10_000,
    cleanupMs = 10_000, endMs = 8_000, drainMs = 2_000, frameMs = 1, handshakeMs = 10_000)

private class VoiceFixture(
    private val scope: CoroutineScope,
    val timing: VoiceAdmissionProbe.Timings = fast(),
    val httpStatus: Int = 200,
    val httpBody: String = VMS,
    val upgradeStatus: Int? = null,
    val ackBody: String = ACK,
    val ackStatus: Int = 200,
    val closeOnHalf: Boolean = true,
    val endGate: CompletableDeferred<Unit>? = null,
    val drainEvent: JsonObject? = null,
    val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
    val scenario: suspend VoiceFixture.() -> Unit = { ready() },
) {
    val events = CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<HttpRequest>()
    val input = CopyOnWriteArrayList<JsonObject>()
    val endBodies = CopyOnWriteArrayList<JsonObject>()
    val firstInput = CompletableDeferred<Unit>()
    val allInput = CompletableDeferred<Unit>()
    val gotEnd = CompletableDeferred<Unit>()
    val half = CompletableDeferred<Unit>()
    lateinit var vm: FakeMuseVm
    lateinit var start: JsonObject
    lateinit var offer: JsonObject
    var sid = -1L
    var urlValid = false
    val probe = VoiceAdmissionProbe(voiceRecord, MuseHttp {
        requests += it
        HttpReply(httpStatus, httpBody.encodeToByteArray())
    }, LinkSocketFactory { url, _ ->
        urlValid = url.endsWith("&app_id=hatch-web") && !url.contains("session_id")
        vm = FakeMuseVm(scope, upgradeStatus)
        if (upgradeStatus == null) {
            val serving = scope.launch { serve() }
            scope.launch { vm.gone.await(); serving.cancel() }
        }
        vm.socket
    }, "0.5", onEvent = events::add, onResult = { noLeaks() }, normalVm = "synthetic-vm-private", timings = timing, monotonicMs = monotonic,
        epochMs = { 1234567890000 })

    private suspend fun serve() = coroutineScope {
        val opening = vm.requests.receive()
        sid = opening.streamId
        check(opening.request.verb == "POST" && opening.request.path.startsWith("/voice/realtime?call_id="))
        check(!opening.request.endBody && opening.request.body.isEmpty())
        check(opening.request.headers.any { it.key == "Content-Type" && it.value == "application/x-ndjson; charset=utf-8" })
        start = MuseJson.parseObject(vm.bodies.receive().chunk.data.decodeToString())!!
        offer = MuseJson.parseObject(vm.bodies.receive().chunk.data.decodeToString())!!
        check(opening.request.path.substringAfter("call_id=") == start.string("call_id"))
        check(vm.controlStreamId == 0L && !vm.registered.isCompleted && vm.control.tryReceive().isFailure)
        launch {
            for (body in vm.bodies) {
                check(body.streamId == sid)
                if (body.chunk.endBody) {
                    check(body.chunk.data.isEmpty())
                    half.complete(Unit)
                    drainEvent?.let { send(it) }
                    if (closeOnHalf) vm.body(sid, ByteArray(0), endBody = true)
                    break
                }
                check(body.chunk.data.last() == 10.toByte())
                input += MuseJson.parseObject(body.chunk.data)!!
                firstInput.complete(Unit)
                if (input.size == 25) allInput.complete(Unit)
            }
        }
        launch {
            for (request in vm.requests) {
                check(request.request.path == "/voice/end-call" && request.request.endBody)
                check(request.request.headers.any { it.key == "Content-Type" && it.value == "application/json" })
                endBodies += MuseJson.parseObject(request.request.body)!!
                gotEnd.complete(Unit)
                endGate?.await()
                vm.respond(request.streamId, ackStatus, ackBody.encodeToByteArray(), endBody = true)
            }
        }
        scenario()
        vm.gone.await()
        currentCoroutineContext().cancelChildren()
    }
    suspend fun send(e: JsonObject) = vm.body(sid, bytes(e))
    fun session(call: String? = null, session: JsonElement = JsonPrimitive("synthetic-session-private"), thread: JsonElement = JsonPrimitive("synthetic-thread-private")) =
        event("hatch.voice.session") { put("call_id", call ?: start.string("call_id")!!); put("session_id", session); put("thread_id", thread) }
    suspend fun ready() { vm.respond(sid, body = bytes(session())) }
    suspend fun run(): VoiceAdmissionProbe.Result {
        val result = probe.run()
        if (::vm.isInitialized) vm.gone.await()
        noLeaks()
        return result
    }
    fun noLeaks() {
        val forbidden = listOf("synthetic-device-private", "synthetic-access-private", "synthetic-refresh-private",
            "synthetic-vm-private", "synthetic-vm-token-private", "synthetic-session-private", "synthetic-thread-private",
            "synthetic-error-private", "synthetic-transcript-private", "synthetic-unknown-type-private", "synthetic-server-body-private",
            "synthetic-exception-private", "different-control-private") + if (::start.isInitialized) listOf(start.string("call_id")!!) else emptyList()
        check(forbidden.none { secret -> events.any { secret in it } }) { "private peer data in diagnostics" }
    }
}

internal suspend fun voiceChecks() {
    test("voice admission schema/order, 25 PCM frames, timestamps, end-call ACK, half-close, no register/refresh/leaks") {
        val f = VoiceFixture(this)
        val r = f.run()
        check(r.admission && r.endCall && r.silenceFrames == 25)
        check(f.urlValid && f.requests.size == 1 && f.requests.single().method == "GET")
        check(f.start.keys == setOf("type", "call_id", "device", "device_id", "call_media_type", "proactive_greeting_enabled"))
        check(f.start.string("type") == "hatch.voice.call.start" && f.start.string("device") == "mcu-wearable")
        check(f.start.string("device_id") == voiceRecord.nodeId && f.start.string("call_media_type") == "audio")
        check(f.start.boolean("proactive_greeting_enabled") == false)
        check(f.offer == event("hatch.voice.capability.offer") { put("end_call_stop", 1) })
        check(f.input.size == 25 && f.input.all {
            it.keys == setOf("type", "audio", "send_timestamp_ms") && it.string("type") == "input_audio_buffer.append" &&
                it.number("send_timestamp_ms") == 1234567890000.0 && Base64.getDecoder().decode(it.string("audio")).let { pcm -> pcm.size == 1920 && pcm.all { b -> b == 0.toByte() } }
        })
        val end = f.endBodies.single()
        check(end.string("call_id") == f.start.string("call_id"))
        check(end.string("thread_id") == "synthetic-thread-private")
        check(Instant.parse(end.string("call_ended_at")) > Instant.parse(end.string("call_started_at")))
        check(f.half.isCompleted)
        check(f.events.any { "sameVm=true tokenRefreshed=false" in it })
    }
    for (status in listOf(401, 503)) test("voice fetch $status fails without refresh, socket or end-call") {
        val f = VoiceFixture(this, httpStatus = status, httpBody = "synthetic-server-body-private")
        val r = f.run()
        check(!r.admission && !r.endCall && f.endBodies.isEmpty())
        check(f.requests.size == 1 && f.requests.single().method == "GET")
        check(r.reason == if (status == 401) "TOKEN_EXPIRED" else "FETCH_FAILED")
    }
    test("voice no VM fails before socket/admission") {
        val f = VoiceFixture(this, httpBody = "{}")
        check(f.run().reason == "NO_VM" && f.endBodies.isEmpty())
    }
    test("voice Noise refusal immediately releases transport wait, no end-call") {
        val f = VoiceFixture(this, upgradeStatus = 403)
        check(f.run().reason == "NOISE_FAILED" && f.endBodies.isEmpty())
        check(f.events.any { "failed HTTP 403" in it })
    }
    for (case in listOf("call", "session", "thread", "duplicate")) test("readiness rejects $case; end-call once") {
        val f = VoiceFixture(this, scenario = {
            val value = when (case) {
                "call" -> session(call = "different-control-private")
                "session" -> session(session = JsonPrimitive(" "))
                "thread" -> session(thread = JsonPrimitive(""))
                else -> session()
            }
            vm.respond(sid, body = bytes(value) + if (case == "duplicate") bytes(value) else ByteArray(0))
        })
        val r = f.run()
        check(!r.admission && r.endCall && f.endBodies.size == 1 && f.input.isEmpty())
    }
    test("thread null is absent in cleanup") {
        val f = VoiceFixture(this, scenario = { vm.respond(sid, body = bytes(session(thread = JsonNull))) })
        check(f.run().admission && "thread_id" !in f.endBodies.single())
    }
    test("HTTP rejection body is private and still ends admission") {
        val f = VoiceFixture(this, scenario = { vm.respond(sid, 403, "synthetic-server-body-private".encodeToByteArray()) })
        check(f.run().reason == "HTTP_REJECTED" && f.endBodies.size == 1 && f.input.isEmpty())
    }
    for (case in listOf("pre-error", "dead", "advisory")) test("voice nested error: $case") {
        val f = VoiceFixture(this, scenario = {
            if (case == "pre-error") vm.respond(sid, body = bytes(err("synthetic-unknown-type-private")))
            else {
                vm.respond(sid, body = bytes(session()) + bytes(err(if (case == "dead") "session_dead" else "synthetic-unknown-type-private")))
            }
        })
        val r = f.run()
        check(r.admission == (case == "advisory") && r.endCall)
        if (case == "advisory") check(f.events.any { "advisoryErrorCount=1" in it })
    }
    test("pre-ready hold survives readiness; no input while held, resumes after release") {
        val f = VoiceFixture(this, scenario = {
            vm.respond(sid, body = bytes(held(true)) + bytes(session()))
            delay(50)
            check(input.isEmpty())
            send(held(false))
        })
        check(f.run().admission)
        check(f.events.any { "holdCount=1" in it })
    }
    test("session_dead interrupts held sender immediately") {
        val f = VoiceFixture(this, scenario = {
            vm.respond(sid, body = bytes(held(true)) + bytes(session()))
            delay(10); send(err("session_dead"))
        })
        check(f.run().reason == "SESSION_DEAD" && f.input.isEmpty())
    }
    test("EOF interrupts held sender immediately") {
        val f = VoiceFixture(this, scenario = {
            vm.respond(sid, body = bytes(held(true)) + bytes(session()))
            vm.body(sid, ByteArray(0), endBody = true)
        })
        check(f.run().reason == "STREAM_ENDED" && f.input.isEmpty())
    }
    for (case in listOf("before", "during", "complete")) test("remote stop $case silence distinguishes completion") {
        val f = VoiceFixture(this, timing = fast().copy(frameMs = 3), scenario = {
            if (case == "before") vm.respond(sid, body = bytes(stop()))
            else {
                ready()
                if (case == "during") firstInput.await() else allInput.await()
                send(stop())
            }
        })
        check(f.run().admission == (case == "complete"))
    }
    for (case in listOf("silent", "nonzero", "rate", "channels", "oversize", "odd", "base64")) test("pre-ready audio validation $case") {
        val f = VoiceFixture(this, scenario = {
            val e = when (case) {
                "nonzero" -> audio(byteArrayOf(1, 0))
                "rate" -> audio(ByteArray(4), rate = 16000)
                "channels" -> audio(ByteArray(4), channels = 2)
                "oversize" -> audio(ByteArray(192002))
                "odd" -> audio(ByteArray(3))
                "base64" -> event("response.audio.delta") { put("delta", "not valid!") }
                else -> audio(ByteArray(4))
            }
            vm.respond(sid, body = bytes(e) + bytes(session()))
        })
        check(f.run().admission == (case == "silent"))
        if (case == "silent") check(f.events.any { "preReadySilentDropCount=1" in it })
    }
    test("audio metrics include maximum size and drain events; transcript and unknown stay private") {
        val f = VoiceFixture(this, drainEvent = audio(ByteArray(192000)), scenario = {
            ready()
            send(audio(ByteArray(4)))
            send(event("response.output_audio.delta") { put("delta", Base64.getEncoder().encodeToString(ByteArray(6))) })
            send(event("response.audio.delta") { put("delta", Base64.getEncoder().encodeToString(ByteArray(8))) })
            send(event("response.output_audio_transcript.done") { put("transcript", "synthetic-transcript-private") })
            send(event("synthetic-unknown-type-private"))
        })
        check(f.run().admission)
        check(f.events.any { "audioDeltaCount=4 audioTotalBytes=192018 audioMaxEventBytes=192000 unknownTypeCount=1" in it })
    }
    for (case in listOf("missing", "false", "string", "http")) test("end-call ACK $case fails independently of admission") {
        val ack = when (case) { "missing" -> "{}"; "false" -> """{"ok":true,"result":{"ok":false}}"""; "string" -> """{"ok":"true","result":{"ok":true}}"""; else -> ACK }
        val f = VoiceFixture(this, ackBody = ack, ackStatus = if (case == "http") 500 else 200)
        val r = f.run()
        check(r.admission && !r.endCall && f.endBodies.size == 1 && f.half.isCompleted)
    }
    test("ACK survives drain timeout and still half-closes") {
        val f = VoiceFixture(this, closeOnHalf = false)
        check(f.run().let { it.admission && it.endCall })
        check(f.half.isCompleted && f.events.any { it == "Voice drain: complete=false" })
    }
    for (whenCancel in listOf("ready", "silence", "end")) test("cancel during $whenCancel: bounded cleanup, exactly one end-call and half-close") {
        val reached = CompletableDeferred<Unit>()
        val gate = if (whenCancel == "end") CompletableDeferred<Unit>() else null
        val f = VoiceFixture(this, timing = fast().copy(frameMs = 10), endGate = gate, scenario = {
            if (whenCancel == "ready") { vm.respond(sid); reached.complete(Unit) }
            else { ready(); if (whenCancel == "silence") { firstInput.await(); reached.complete(Unit) } }
        })
        val job = launch { f.probe.run() }
        if (whenCancel == "end") f.gotEnd.await() else reached.await()
        job.cancel()
        gate?.complete(Unit)
        job.join()
        f.vm.gone.await()
        check(f.endBodies.size == 1 && f.half.isCompleted && f.probe.result?.endCall == true)
        f.noLeaks()
    }
    test("forced socket close skips dead-transport end request without waiting full cleanup") {
        val reached = CompletableDeferred<Unit>()
        val f = VoiceFixture(this, scenario = { vm.respond(sid); reached.complete(Unit) })
        val job = launch { f.probe.run() }
        reached.await(); f.probe.close(); job.cancelAndJoin()
        check(f.endBodies.isEmpty() && f.probe.result?.endCall == false)
        f.noLeaks()
    }
    test("readiness timeout covers HTTP plus ready from stream open") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val f = VoiceFixture(virtual, timing = fast().copy(readyMs = 40), monotonic = { clock.now },
                scenario = { vm.respond(sid) })
            val result = virtual.async { f.run() }
            clock.advanceBy(39); check(!result.isCompleted)
            clock.advanceBy(1); check(result.isCompleted)
            check(result.await().reason == "READY_TIMEOUT" && f.endBodies.size == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("held input times out overall; no frames sent") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val f = VoiceFixture(virtual, timing = fast().copy(bodyMs = 180), monotonic = { clock.now },
                scenario = { vm.respond(sid, body = bytes(held(true)) + bytes(session())) })
            val result = virtual.async { f.run() }
            clock.advanceBy(179); check(!result.isCompleted)
            clock.advanceBy(1); check(result.isCompleted)
            check(result.await().reason == "HOLD_TIMEOUT" && f.input.isEmpty() && f.endBodies.size == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("NDJSON split UTF-8, CRLF, blanks and joined records") {
        val seen = mutableListOf<JsonObject>()
        val decoder = VoiceNdjson(seen::add)
        val wire = "\r\n{\"type\":\"日本語\"}\r\n{\"type\":\"ok\"}\n".encodeToByteArray()
        wire.forEach { decoder.feed(byteArrayOf(it)) }
        decoder.finish()
        check(seen.map { it.string("type") } == listOf("日本語", "ok"))
    }
    for (case in listOf("limit", "truncated", "utf8", "nonobject", "json")) test("NDJSON bounded strict rejection $case") {
        val decoder = VoiceNdjson { }
        var reason: VoiceFailure? = null
        try {
            when (case) {
                "limit" -> { decoder.feed(ByteArray(1024 * 1024) { 65 }); decoder.feed(byteArrayOf(65)) }
                "truncated" -> { decoder.feed("{}".encodeToByteArray()); decoder.finish() }
                "utf8" -> decoder.feed(byteArrayOf(0xc3.toByte(), 10))
                "nonobject" -> decoder.feed(line("[]"))
                else -> decoder.feed(line("{bad}"))
            }
        } catch (e: VoiceProtocolException) { reason = e.reason }
        check(reason != null)
    }
    test("channel capacity 64, overflow fails, post-close residual is harmless") {
        val frame = MuseServiceFrame(1, MuseServiceFrame.Payload.Body(MuseBodyChunk(ByteArray(0), false)))
        val full = VoiceFrames()
        repeat(64) { full.offer(frame) }
        check(!full.overflow.get())
        full.offer(frame)
        check(full.overflow.get())
        repeat(64) { full.channel.receive() }
        check(full.channel.receiveCatching().exceptionOrNull() is VoiceProtocolException)
        val closed = VoiceFrames()
        closed.channel.close(); repeat(65) { closed.offer(frame) }
        check(!closed.overflow.get())
    }
    test("real duplex receiver accepts fragmented readiness and rejects truncated final line") {
        for (truncated in listOf(false, true)) {
            val f = VoiceFixture(this, scenario = {
                vm.respond(sid)
                val wire = bytes(session())
                vm.body(sid, wire.copyOfRange(0, 7))
                vm.body(sid, wire.copyOfRange(7, wire.size - if (truncated) 1 else 0), endBody = truncated)
            })
            check(f.run().admission == !truncated)
        }
    }
    test("real duplex NDJSON rejects a line above 1 MiB and attempts cleanup") {
        val f = VoiceFixture(this, scenario = {
            vm.respond(sid)
            vm.body(sid, ByteArray(VoiceNdjson.MAX_LINE_BYTES + 1) { 65 })
        })
        check(f.run().reason == "LINE_TOO_LARGE" && f.endBodies.size == 1)
    }
    test("virtual time: duplex channel overflow propagates explicit failure without blocking readLoop") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val f = VoiceFixture(virtual, timing = VoiceAdmissionProbe.Timings(), monotonic = { clock.now }, scenario = {
                vm.respond(sid)
                repeat(100) { send(event("synthetic-unknown-type-private")) }
            })
            val job = virtual.async { f.run() }
            clock.advanceBy(10_000)
            check(job.isCompleted && job.await().reason == "CHANNEL_OVERFLOW" && f.endBodies.size == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("transport disconnect after open wakes HTTP/NDJSON waits immediately") {
        val f = VoiceFixture(this, scenario = { vm.hangUp() })
        check(!f.run().admission && !f.probe.result!!.endCall)
    }
    test("duplex listener precedes immediate response, stream zero is not control, body gate uses send lock") {
        val vm = FakeMuseVm(this)
        val ready = CompletableDeferred<Unit>()
        var sends = 0
        val socket = object : LinkSocket {
            override suspend fun send(bytes: ByteArray) {
                vm.socket.send(bytes)
                if (++sends >= 3) { repeat(5) { yield() } }
            }
            override suspend fun receive() = vm.socket.receive()
            override fun close() = vm.socket.close()
        }
        val session = GadgetSession(socket, JsonObject(emptyMap()), { _, _ -> JsonObject(emptyMap()) },
            registerDevice = false, onTransportReady = { ready.complete(Unit) })
        val running = launch { session.run() }
        ready.await()
        val saw = CompletableDeferred<Unit>()
        val peer = launch {
            val req = vm.requests.receive()
            vm.respond(0, 403, endBody = true) // Must not route through control HTTP handling.
            vm.respond(req.streamId)
        }
        val sid = session.openDuplexStream("POST", "/duplex") { saw.complete(Unit) }!!
        saw.await(); peer.join()
        check(running.isActive && !session.isRegistered && vm.controlStreamId == 0L)
        check(!session.sendStreamBody(sid, byteArrayOf(1), canSend = { false }))
        check(vm.bodies.tryReceive().isFailure)
        session.sendStreamBody(sid, ByteArray(0), endBody = true)
        check(vm.bodies.receive().chunk.endBody)
        session.close(); running.join()
    }
    test("stream open send failure before admission sends no end-call") {
        val vm = FakeMuseVm(this)
        var sends = 0
        val events = mutableListOf<String>()
        val broken = object : LinkSocket {
            override suspend fun send(bytes: ByteArray) {
                if (++sends == 3) throw java.io.IOException("synthetic-exception-private")
                vm.socket.send(bytes)
            }
            override suspend fun receive() = vm.socket.receive()
            override fun close() = vm.socket.close()
        }
        val probe = VoiceAdmissionProbe(voiceRecord, MuseHttp { HttpReply(200, VMS.encodeToByteArray()) },
            LinkSocketFactory { _, _ -> broken }, "0.5", onEvent = events::add, timings = fast())
        check(probe.run().reason == "STREAM_OPEN")
        vm.gone.await()
        check(vm.requests.tryReceive().isFailure && events.none { "synthetic-exception-private" in it })
        check(events.any { it == "Voice end: NOT_SENT admissionSent=false" })
    }
    test("cancel during fetch performs no socket or end-call") {
        val fetching = CompletableDeferred<Unit>()
        var opened = false
        val probe = VoiceAdmissionProbe(voiceRecord, MuseHttp { fetching.complete(Unit); awaitCancellation() },
            LinkSocketFactory { _, _ -> opened = true; error("unexpected") }, "0.5", timings = fast())
        val job = launch { probe.run() }
        fetching.await(); job.cancelAndJoin()
        check(!opened && probe.result?.reason == "CANCELLED" && probe.result?.endCall == false)
    }
    test("virtual time: fetch deadline 15s, no refresh/open/end-call") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            var count = 0
            val probe = VoiceAdmissionProbe(voiceRecord, MuseHttp { count++; awaitCancellation() },
                LinkSocketFactory { _, _ -> error("must not open") }, "0.5", monotonicMs = { clock.now })
            val job = virtual.async { probe.run() }
            clock.advanceBy(14999); check(!job.isCompleted)
            clock.advanceBy(1); check(job.isCompleted && job.await().reason == "FETCH_TIMEOUT" && count == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("virtual time: end request plus drain cleanup never exceeds 10s") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val gate = CompletableDeferred<Unit>()
            val f = VoiceFixture(virtual, timing = VoiceAdmissionProbe.Timings(), monotonic = { clock.now },
                endGate = gate, closeOnHalf = false)
            val job = virtual.async { f.run() }
            clock.advanceBy(10999); check(!job.isCompleted)
            clock.advanceBy(1); check(job.isCompleted && !job.await().endCall && f.endBodies.size == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("virtual time: default readiness deadline is exactly 35s from open") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val f = VoiceFixture(virtual, timing = VoiceAdmissionProbe.Timings(), monotonic = { clock.now }, scenario = { vm.respond(sid) })
            val job = virtual.async { f.run() }
            clock.advanceBy(34_999); check(!job.isCompleted)
            clock.advanceBy(1); check(job.isCompleted)
            check(job.await().reason == "READY_TIMEOUT" && f.endBodies.size == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("virtual time: default held body deadline is 60s, cleanup separate") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val f = VoiceFixture(virtual, timing = VoiceAdmissionProbe.Timings(), monotonic = { clock.now },
                scenario = { vm.respond(sid, body = bytes(held(true)) + bytes(session())) })
            val job = virtual.async { f.run() }
            clock.advanceBy(59_999); check(!job.isCompleted && f.input.isEmpty())
            clock.advanceBy(1); check(job.isCompleted && job.await().reason == "HOLD_TIMEOUT")
            check(f.endBodies.size == 1)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("virtual time: default drain deadline exactly 2s preserves ACK") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val f = VoiceFixture(virtual, timing = VoiceAdmissionProbe.Timings(), closeOnHalf = false, monotonic = { clock.now })
            val job = virtual.async { f.run() }
            clock.advanceBy(1000); check(f.input.size == 25 && f.half.isCompleted && !job.isCompleted)
            clock.advanceBy(1999); check(!job.isCompleted)
            clock.advanceBy(1); check(job.isCompleted && job.await().let { it.admission && it.endCall })
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    for (immediate in listOf(false, true)) test("virtual time: service stop bound, immediate close=$immediate") {
        val clock = VoiceTestClock()
        val virtual = CoroutineScope(SupervisorJob() + clock)
        try {
            val owner = VoiceTaskOwner()
            var closed = false
            owner.start(virtual, true, false) { try { awaitCancellation() } finally { withContext(NonCancellable) { delay(10000) } } }
            clock.advanceBy(0)
            val stopping = virtual.async { owner.stop(immediate) { closed = true } }
            clock.advanceBy(0); check(closed == immediate && owner.busy)
            clock.advanceBy(if (immediate) 1999 else 2999); check(!stopping.isCompleted)
            clock.advanceBy(1); check(stopping.isCompleted && !stopping.await() && closed && owner.busy)
            clock.advanceBy(10000); check(!owner.busy)
        } finally { virtual.cancel(); clock.advanceBy(0) }
    }
    test("service slot rejects unpaired/pairing/duplicate including cancelled cleanup") {
        val owner = VoiceTaskOwner()
        check(!owner.start(this, paired = false, pairing = false) { error("unexpected") })
        check(!owner.start(this, paired = true, pairing = true) { error("unexpected") })
        val entered = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        check(owner.start(this, paired = true, pairing = false) {
            try { entered.complete(Unit); awaitCancellation() }
            finally { withContext(NonCancellable) { cleaning.complete(Unit); release.await() } }
        })
        entered.await(); check(!owner.start(this, true, false) { error("duplicate") })
        owner.job!!.cancel(); cleaning.await()
        check(owner.busy && !owner.start(this, true, false) { error("duplicate in cleanup") })
        release.complete(Unit); owner.job!!.join()
        check(owner.start(this, true, false) { }); owner.job!!.join()
    }
    test("normal link observation separates maintained, recovered, failed and unobserved") {
        val observation = VoiceLinkObservation()
        observation.begin(false); observation.connection(true); observation.finish()
        check(observation.label().startsWith("未確認"))
        observation.begin(true); observation.finish(); check(observation.label().startsWith("PASS"))
        observation.begin(true); observation.connection(false); observation.finish(); check(observation.label().startsWith("FAIL"))
        observation.connection(true); check(observation.label().startsWith("競合"))
    }
    test("normal registered link stays usable while separate voice-only session runs") {
        val normalVm = FakeMuseVm(this, behaviour = FakeMuseVm.Behaviour(ackRegister = true))
        val registered = CompletableDeferred<Unit>()
        val normal = GadgetSession(normalVm.socket, MuseApi.registerParams(voiceRecord.nodeId, "0.5"),
            { _, _ -> LinkResult.error("unsupported") }, onRegistered = { registered.complete(Unit) })
        val normalJob = launch { normal.run() }
        registered.await()
        val f = VoiceFixture(this, scenario = {
            ready()
            check(normal.isRegistered && normalVm.invoke("device.guide")!!.boolean("ok") == true)
        })
        check(f.run().admission && normal.isRegistered)
        check(normalVm.invoke("device.guide")!!.boolean("ok") == true)
        normal.close(); normalJob.join()
    }
}
