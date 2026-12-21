// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.core.muse.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.*

private var passed15 = 0
private inline fun test15(name: String, block: () -> Unit) { block(); passed15++; println("PASS v15 $name") }
private fun recorded15(samples: Int = 32_000, amplitude: Int = 500, reason: StopReason = StopReason.USER_STOP): PttRecording {
    val r = PttRecorder(); r.append(ShortArray(samples) { amplitude.toShort() }); return r.finish(reason)
}
private fun pending15(now: () -> Long = { 0L }): Pair<PttRecordingSession, ByteArray> {
    val session = PttRecordingSession(now); val id = session.begin(false)!!
    val wav = recorded15().wav!!; check(session.captured(id, PttRecording(wav, RecordingDiagnostics())))
    return session to wav
}
private class Time15 : PttWait {
    var ms = 0L
    var tick: () -> Unit = {}
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        repeat(8) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        ms += timeoutMs; tick(); yield()
        return events.tryReceive().getOrNull()
    }
}
private class Transport15 : PttTransport {
    var status: Int? = 200
    var reply: HttpReply? = HttpReply(200, "{\"message_id\":\"synthetic\"}".toByteArray())
    var live = true; var sends = 0; var closes = 0; var byteCount = 0; var stall = false
    var emit: (PttSignal) -> Unit = {}
    var afterSend: () -> Unit = {}
    override suspend fun subscribe(emit: (PttSignal) -> Unit) { this.emit = emit; status?.let { emit(PttSignal.Opened(it)) } }
    override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply? {
        sends++; byteCount = body.size
        val json = MuseJson.parse(body) as JsonObject
        check(json["message"] == JsonPrimitive(""))
        check(json["items"]!!.jsonArray.size == 1)
        check(json["items"]!!.jsonArray[0].jsonObject["type"] == JsonPrimitive("file"))
        check("output_modality" !in json && "device" !in json)
        val chunks = (body.size + PttProtocol.CHUNK_BYTES - 1) / PttProtocol.CHUNK_BYTES
        progress(chunks, chunks, true)
        afterSend()
        if (stall) awaitCancellation()
        return reply
    }
    override fun alive() = live
    override suspend fun close() { closes++ }
}

fun main() = runBlocking {
    for (n in listOf(0, 1, 23_999, 24_000, 32_000, 880_000, 900_000)) test15("WAV length and little endian header $n") {
        val result = recorded15(n)
        if (n < 24_000) { check(result.wav == null && result.diagnostics.recordOutcome == RecordOutcome.TOO_SHORT) }
        else {
            val wav = result.wav!!; val samples = min(n, 880_000)
            val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            check(wav.size == 44 + samples * 2)
            check(String(wav, 0, 4) == "RIFF" && String(wav, 8, 8) == "WAVEfmt " && String(wav, 36, 4) == "data")
            check(b.getInt(4) == wav.size - 8 && b.getInt(16) == 16 && b.getShort(20).toInt() == 1 && b.getShort(22).toInt() == 1)
            check(b.getInt(24) == 16_000 && b.getInt(28) == 32_000 && b.getShort(32).toInt() == 2 && b.getShort(34).toInt() == 16)
            check(b.getInt(40) == samples * 2 && b.getShort(44).toInt() == 500)
            check(result.diagnostics.durationMs == samples * 1000L / 16_000 && wav.size < PttProtocol.MAX_WAV_BYTES)
        }
    }
    for (amp in listOf(0, 149, 299, 300, 500)) test15("peak floor inclusive $amp") {
        val d = recorded15(amplitude = amp).diagnostics
        check(d.peakRms == amp.toDouble() && d.p90Rms == amp.toDouble())
        check(d.recordOutcome == if (amp >= 300) RecordOutcome.OK else RecordOutcome.SILENT)
    }
    for (frames in listOf(2, 3, 20)) test15("active duration OR survives long silence $frames") {
        val r = PttRecorder()
        repeat(200) { r.append(ShortArray(1600)) }
        // Append active frames after 20 seconds of silence.
        repeat(frames) { r.append(ShortArray(1600) { 600 }) }
        val out = r.finish(StopReason.USER_STOP)
        check(out.diagnostics.recordOutcome == if (frames >= 3) RecordOutcome.OK else RecordOutcome.SILENT)
        check(out.diagnostics.activeRatio < .12)
    }
    for (frames in listOf(2, 3)) test15("active ratio inclusive boundary $frames") {
        val r = PttRecorder()
        repeat(25) { frame -> r.append(ShortArray(1600) { if (frame < frames) 600 else 0 }) }
        check(r.finish(StopReason.USER_STOP).diagnostics.recordOutcome == if (frames == 3) RecordOutcome.OK else RecordOutcome.SILENT)
    }
    test15("two spikes plus quiet speech uses p90 and accepts") {
        val r = PttRecorder(); repeat(20) { frame -> r.append(ShortArray(1600) { if (frame < 2) 8000 else 400 }) }
        val d = r.finish(StopReason.USER_STOP).diagnostics
        check(d.p90Rms == 400.0 && d.peakRms == 8000.0 && d.activeRatio == 1.0 && d.recordOutcome == RecordOutcome.OK)
    }
    test15("trailing partial frame is not counted as 100ms speech") {
        val r = PttRecorder(); r.append(ShortArray(160_000)); r.append(ShortArray(3200) { 500 }); r.append(ShortArray(1) { 500 })
        check(r.finish(StopReason.USER_STOP).diagnostics.recordOutcome == RecordOutcome.SILENT)
    }
    for (reason in listOf(StopReason.USER_CANCEL, StopReason.ABORT)) test15("capture erases on $reason") {
        val result = recorded15(reason = reason)
        check(result.wav == null && result.diagnostics.recordOutcome == if (reason == StopReason.USER_CANCEL) RecordOutcome.CANCELED else RecordOutcome.ABORTED)
    }
    for (rate in listOf(16_000, 24_000, 44_100, 48_000)) {
        for (seconds in listOf(2, 55, 56)) test15("resample $rate length $seconds seconds exact 55s cap") {
            val r = PttRecorder(rate)
            val chunk = ShortArray(rate / 100) { 700 }
            repeat(seconds * 100) { r.append(chunk) }
            val out = r.finish(StopReason.MAX_DURATION)
            check(out.wav!!.size == 44 + min(seconds, 55) * 32_000)
            check(out.diagnostics.recordOutcome == RecordOutcome.OK)
        }
        test15("resampler $rate arbitrary batch boundaries identical") {
            val pcm = ShortArray(rate * 2 + 73) { (sin(2 * PI * 600 * it / rate) * 1000).toInt().toShort() }
            fun output(size: Int): List<Short> {
                val r = PttResampler(rate); val out = mutableListOf<Short>()
                var offset = 0
                while (offset < pcm.size) { val n = min(size, pcm.size - offset); r.feed(pcm.copyOfRange(offset, offset + n), emit = out::add); offset += n }
                return out
            }
            val whole = output(pcm.size)
            check(whole.size.toLong() == pcm.size.toLong() * 16_000 / rate)
            check(whole == output(137))
        }
        if (rate > 16_000) test15("resampler $rate suppresses out of band energy") {
            fun rms(freq: Int): Double {
                val r = PttResampler(rate); var sum = 0.0; var count = 0
                r.feed(ShortArray(rate) { (sin(2 * PI * freq * it / rate) * 10_000).toInt().toShort() }) {
                    if (count > 100) sum += it.toDouble() * it; count++
                }
                return sqrt(sum / (count - 101))
            }
            check(rms(1000) > 6000 && rms(10_000) < 1000)
        }
    }
    test15("unsupported rate rejects") { check(runCatching { PttResampler(8_000) }.isFailure) }
    test15("cleared recorder cannot retain or reuse PCM") {
        val r = PttRecorder(); r.append(ShortArray(1000) { 500 }); r.clear()
        check(runCatching { r.append(shortArrayOf(1)) }.isFailure)
        check(runCatching { r.finish(StopReason.USER_STOP) }.isFailure)
    }
    for (first in StopReason.entries) for (second in StopReason.entries) test15("CAS first winner $first vs $second") {
        val gate = PttStopGate(); check(gate.request(first)); check(!gate.request(second)); check(gate.reason() == first)
    }
    test15("stop/max/cancel race has exactly one winner") {
        val pool = Executors.newFixedThreadPool(4)
        try {
            repeat(100) {
                val gate = PttStopGate(); val start = CountDownLatch(1)
                val futures = StopReason.entries.map { reason -> pool.submit<Boolean> { start.await(); gate.request(reason) } }
                start.countDown(); check(futures.count { it.get(2, TimeUnit.SECONDS) } == 1)
            }
        } finally { pool.shutdownNow() }
    }
    test15("idle preparing recording sending wait completed and cooldown") {
        var now = 0L; val s = PttRecordingSession { now }
        check(s.snapshot.phase == PttPhase.IDLE)
        val id = s.begin(true)!!; check(s.snapshot.phase == PttPhase.PREPARING_BT && s.begin(false) == null)
        s.recording(id, RecordingDiagnostics(durationMs = 1700)); check(s.snapshot.phase == PttPhase.RECORDING)
        val wav = recorded15().wav!!; check(s.captured(id, PttRecording(wav, RecordingDiagnostics())))
        check(s.snapshot.phase == PttPhase.SENDING && s.snapshot.hasPendingWav && s.snapshot.pendingWavBytes == wav.size)
        s.acknowledge(id); check(s.wav(id) == null && wav.all { it == 0.toByte() } && s.snapshot.phase == PttPhase.WAITING_REPLY)
        s.probe(id, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.OK_REPLY, retryAfterMs = 2000))
        check(s.snapshot.phase == PttPhase.COMPLETED && s.begin(false) == null)
        now = 1999; check(s.begin(false) == null); now = 2000; check(s.begin(false) != null)
    }
    for (reason in StopReason.entries) test15("session stop request $reason ignores stale and sending cancel") {
        val (s, _) = pending15(); val id = s.snapshot.sessionId
        check(!s.request(id - 1, reason)); check(!s.request(id, reason))
        s.acknowledge(id); check(!s.request(id, reason))
    }
    for (result in listOf(PttResult.SEND_UNKNOWN, PttResult.SEND_REJECTED, PttResult.SUBSCRIBE_REJECTED, PttResult.SUBSCRIBE_TIMEOUT, PttResult.LINK_LOST)) test15("preack failure $result holds WAV and retries exactly once") {
        val (s, wav) = pending15(); val id = s.snapshot.sessionId
        s.probe(id, PttProbeSnapshot(PttPhase.FINISHED, result = result))
        check(s.snapshot.phase == PttPhase.RETRY_PENDING && s.wav(id) === wav)
        check(s.retry(id)); check(!s.retry(id)); check(s.snapshot.phase == PttPhase.SENDING && s.snapshot.retryCount == 1)
        s.acknowledge(id); check(s.wav(id) == null && wav.all { it == 0.toByte() })
    }
    for (action in listOf("discard", "mode", "call", "new", "quit", "forget", "destroy", "ttl")) test15("WAV erased and reference dropped at $action") {
        var now = 0L; val (s, wav) = pending15 { now }; val id = s.snapshot.sessionId
        s.probe(id, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.SEND_UNKNOWN))
        when (action) {
            "new" -> check(s.begin(false) != null)
            "ttl" -> { now = 599_999; check(!s.expire()); now = 600_000; check(s.expire()) }
            else -> check(s.discard(id))
        }
        check(s.wav(id) == null && wav.all { it == 0.toByte() } && !s.snapshot.hasPendingWav)
    }
    test15("activity recreation and background do not expire pending memory") {
        var now = 0L; val (s, wav) = pending15 { now }; val id = s.snapshot.sessionId
        s.unavailable(id); now = 300_000
        val ui = UiState.derive(UiInput(paired = true, mode = UiMode.PTT, pttProbe = s.snapshot, compact = true))
        check(ui.orbEnabled && ui.showPttDiscard && s.wav(id) === wav)
    }
    test15("late capture after quit is zeroed and cannot send") {
        val s = PttRecordingSession { 0 }; val id = s.begin(false)!!; s.discard()
        val wav = recorded15().wav!!
        check(!s.captured(id, PttRecording(wav, RecordingDiagnostics())) && wav.all { it == 0.toByte() })
        check(s.snapshot.phase == PttPhase.IDLE)
    }
    test15("late probe callback cannot overwrite a new recording") {
        val (s, _) = pending15(); val old = s.snapshot.sessionId; s.discard(); val id = s.begin(false)!!
        s.probe(old, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.LINK_LOST))
        s.acknowledge(old); check(!s.discard(old) && s.snapshot.sessionId == id && s.snapshot.phase == PttPhase.PREPARING_BT)
    }
    test15("mode switch preserves cooldown and matching deadline clears it") {
        var now = 0L; val (s, _) = pending15 { now }; val id = s.snapshot.sessionId
        s.acknowledge(id)
        s.probe(id, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.OK_REPLY, retryAfterMs = 2000))
        s.discard(id); check(s.begin(false) == null)
        now = 2000; s.releaseCooldown(1000); check(s.snapshot.retryAfterMs == 2000L)
        s.releaseCooldown(2000); check(s.snapshot.retryAfterMs == 0L && s.begin(false) != null)
    }
    test15("old audio focus callback cannot abort new recording or an upload") {
        val s = PttRecordingSession { 0 }; val old = s.begin(false)!!
        check(s.interruptRecording(old))
        check(s.begin(false) == null && s.snapshot.active)
        check(!s.captured(old, PttRecording(null, RecordingDiagnostics(recordOutcome = RecordOutcome.ABORTED))))
        val id = s.begin(false)!!
        check(!s.interruptRecording(old) && s.snapshot.sessionId == id)
        val wav = recorded15().wav!!; check(s.captured(id, PttRecording(wav, RecordingDiagnostics())))
        check(!s.interruptRecording(id) && s.wav(id) === wav)
    }
    test15("retry at expired TTL erases WAV and cannot upload") {
        var now = 0L; val (s, wav) = pending15 { now }; val id = s.snapshot.sessionId
        s.unavailable(id); now = 600_000
        check(!s.retry(id) && s.snapshot.phase == PttPhase.IDLE && wav.all { it == 0.toByte() })
    }
    test15("parallel retry is single winner") {
        val (s, _) = pending15(); val id = s.snapshot.sessionId; s.unavailable(id)
        val tasks = (1..20).map { async(Dispatchers.Default) { s.retry(id) } }
        check(tasks.awaitAll().count { it } == 1 && s.snapshot.retryCount == 1)
    }
    for (phase in PttPhase.entries) test15("PTT mode $phase automatic start readiness and voice-close isolation") {
        val p = PttProbeSnapshot(phase)
        val allowed = pttAllowsAutomaticStart(UiMode.PTT, p)
        val auto = AutoCallController(previousPhase = VoicePhase.ENDING, hadAudioReady = true)
        val c = AutoCallController.Conditions(allowed, true, true, p.active, VoicePhase.IDLE, false)
        check(allowed == (phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED)))
        check(auto.launch(true, false, false, c, 0) == allowed)
        check(!auto.observe(VoiceSnapshot(), pttAllowsAutomaticCall(UiMode.PTT, p), true))
    }
    test15("call mode automatic behavior remains available") { check(pttAllowsAutomaticCall(UiMode.CALL, PttProbeSnapshot())) }
    for (message in listOf(null, "", "  \n\t")) test15("voice only message null or blank ${message?.length}") {
        val body = MuseJson.parse(PttProtocol.voiceBody(recorded15().wav!!, "CANARY_ID", message))!!.jsonObject
        check(body["items"]!!.jsonArray.size == 1 && body["items"]!!.jsonArray[0].jsonObject["type"] == JsonPrimitive("file"))
        check("output_modality" !in body && "device" !in body)
    }
    test15("WAV over 2MiB fails before JSON") {
        val failure = runCatching { PttProtocol.voiceBody(ByteArray(PttProtocol.MAX_WAV_BYTES + 1), "synthetic") }.exceptionOrNull()
        check(failure is PttBounds && failure.kind == BoundsKind.WAV_2M)
    }
    for (compact in listOf(false, true)) for (phase in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING, PttPhase.SENDING, PttPhase.WAITING_REPLY, PttPhase.RETRY_PENDING, PttPhase.COMPLETED)) test15("UI phase $phase compact=$compact") {
        val p = PttProbeSnapshot(phase, recording = RecordingDiagnostics(durationMs = 50_000), hasPendingWav = phase == PttPhase.RETRY_PENDING)
        val u = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT, pttProbe = p, compact = compact))
        check(u.surface == Surface.LIGHT && u.endEnabled)
        check(u.showPttDiscard == (phase == PttPhase.RETRY_PENDING))
        check(u.modeSwitchEnabled == !p.active && u.settingsEnabled == (phase !in setOf(PttPhase.SENDING, PttPhase.WAITING_REPLY)) && u.autoSwitchEnabled == !p.active)
        if (phase == PttPhase.RECORDING) check(u.orbLabel == "送信 / 停止" && u.capsuleText.contains("あと5秒") && u.ringProgress in .90f..1f && u.pttRecording)
        if (phase in listOf(PttPhase.SENDING, PttPhase.WAITING_REPLY)) check(!u.orbEnabled)
    }
    for (r in PttResult.entries) test15("completion $r never labels an empty reply success") {
        val p = PttProbeSnapshot(PttPhase.COMPLETED, result = r)
        val u = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT, pttProbe = p))
        check(!u.capsuleText.contains("返信が届きました"))
    }
    for (status in listOf(400, 408, 413, 429, 503)) test15("rejected retry primary action $status") {
        val p = PttProbeSnapshot(PttPhase.RETRY_PENDING, result = PttResult.SEND_REJECTED, diagnostics = PttDiagnostics(ackStatus = status))
        val u = UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = p))
        check(u.orbLabel == if (status in listOf(400, 413)) "破棄する" else "再送する")
    }
    for (outcome in listOf(RecordOutcome.TOO_SHORT, RecordOutcome.SILENT, RecordOutcome.CANCELED, RecordOutcome.ABORTED)) test15("recording rejection distinct UI $outcome") {
        val u = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT,
            pttProbe = PttProbeSnapshot(recording = RecordingDiagnostics(recordOutcome = outcome))))
        check(u.capsuleText == when(outcome) { RecordOutcome.TOO_SHORT -> "短すぎます"; RecordOutcome.SILENT -> "音が入っていません"; RecordOutcome.CANCELED -> "キャンセルしました"; else -> "録音できませんでした" })
    }
    test15("valid ack erases WAV before held structured reply exceeds bounds") {
        val time = Time15(); val t = Transport15(); val s = PttRecordingSession { time.ms }
        val id = s.begin(false)!!; val wav = recorded15().wav!!
        s.captured(id, PttRecording(wav, RecordingDiagnostics()))
        val transcript = buildJsonObject { put("messages", buildJsonArray { add(buildJsonObject {
            put("role", JsonPrimitive("assistant")); put("id", JsonPrimitive("r1"))
            put("content", buildJsonArray { add(buildJsonObject {
                put("type", JsonPrimitive("text")); put("text", JsonPrimitive("x".repeat(65_537)))
            }) })
        }) }) }
        t.afterSend = { t.emit(PttSignal.Event(buildJsonObject {
            put("type", JsonPrimitive("event")); put("event", JsonPrimitive("delta.message_done"))
            put("payload", buildJsonObject { put("message_id", JsonPrimitive("r1"))
                put("parent_message_id", JsonPrimitive("synthetic")); put("transcript", transcript) })
        })) }
        val probe = PttProbe(t, "synthetic", now = { time.ms }, wait = time, onSnapshot = { s.probe(id, it) })
        val result = probe.runWithWav({ s.wav(id) ?: error("expired") }, onAcknowledged = { s.acknowledge(id) })
        check(result.result == PttResult.BOUNDS && result.diagnostics.boundsKind == BoundsKind.REPLY_BYTES)
        check(s.snapshot.phase == PttPhase.COMPLETED && s.wav(id) == null && wav.all { it == 0.toByte() })
    }
    // Real probe, synthetic transport; exercise subscribe-before-send and ack erasure contract.
    for (mode in listOf("ack", "subscribe403", "subscribeTimeout", "unknown", "rejected", "linkSending", "linkWaiting", "quitSending", "quitWaiting", "max")) {
        val time = Time15(); val t = Transport15(); val s = PttRecordingSession { time.ms }; val id = s.begin(false)!!
        val wav = recorded15(if (mode == "max") 880_000 else 32_000).wav!!
        s.captured(id, PttRecording(wav, RecordingDiagnostics()))
        if (mode == "subscribe403") t.status = 403
        if (mode == "subscribeTimeout") t.status = null
        if (mode == "unknown") t.reply = null
        if (mode == "rejected") t.reply = HttpReply(413, "CANARY_BODY".toByteArray())
        if (mode in listOf("linkSending", "quitSending")) t.stall = true
        val logs = mutableListOf<String>(); val views = mutableListOf<String>()
        val p = PttProbe(t, "CANARY_ID", now = { time.ms }, wait = time,
            onSnapshot = { s.probe(id, it); views.add(s.snapshot.toString()) }, onEvent = logs::add)
        time.tick = {
            when {
                mode == "linkSending" && t.sends > 0 -> t.live = false
                mode == "linkWaiting" && s.snapshot.phase == PttPhase.WAITING_REPLY -> t.live = false
                mode == "quitSending" && t.sends > 0 -> { s.discard(); p.cancel() }
                mode == "quitWaiting" && s.snapshot.phase == PttPhase.WAITING_REPLY -> { s.discard(); p.cancel() }
            }
        }
        val result = p.runWithWav({ check(t.status in 200..299); s.wav(id) ?: error("expired") }, onAcknowledged = { s.acknowledge(id) })
        test15("probe integration $mode transport cleanup and state") {
            check(t.closes == 1)
            when (mode) {
                "subscribe403", "subscribeTimeout" -> check(t.sends == 0 && s.snapshot.phase == PttPhase.RETRY_PENDING)
                "unknown", "rejected", "linkSending" -> check(t.sends == 1 && s.snapshot.phase == PttPhase.RETRY_PENDING && s.wav(id) === wav)
                "quitSending", "quitWaiting" -> check(s.wav(id) == null && wav.all { it == 0.toByte() } && s.snapshot.phase == PttPhase.IDLE)
                else -> check(t.sends == 1 && s.wav(id) == null && wav.all { it == 0.toByte() } && s.snapshot.phase == PttPhase.COMPLETED)
            }
            if (mode == "max") check(result.diagnostics.sentChunks == (t.byteCount + 16_383) / 16_384 && t.byteCount > 2_300_000)
        }
        test15("probe integration $mode diagnostics have no private content") {
            check((logs + views).none { "CANARY" in it || "data_base64" in it || "activity_text" in it })
        }
    }
    test15("55s WAV traverses real SessionPttTransport and 144 encrypted synthetic VM chunks") {
        withTimeout(15_000) { coroutineScope {
            val vm = FakeMuseVm(this, behaviour = FakeMuseVm.Behaviour(ackRegister = true))
            val registered = CompletableDeferred<Unit>()
            val link = GadgetSession(vm.socket, MuseApi.registerParams("synthetic", "0.15"),
                { _, _ -> LinkResult.error("unsupported") }, onRegistered = { registered.complete(Unit) })
            val runner = launch { link.run() }
            try {
                registered.await()
                val s = PttRecordingSession { System.nanoTime() / 1_000_000 }
                val id = s.begin(false)!!; val wav = recorded15(880_000).wav!!
                s.captured(id, PttRecording(wav, RecordingDiagnostics()))
                val probe = PttProbe(SessionPttTransport(link) { true }, "synthetic",
                    onSnapshot = { s.probe(id, it) })
                val task = async { probe.runWithWav({ s.wav(id) ?: error("expired") },
                    onAcknowledged = { s.acknowledge(id) }) }
                val sub = vm.requests.receive()
                check(sub.request.path == "/chat/subscribe" && vm.requests.tryReceive().isFailure)
                val rows = listOf(
                    """{"type":"event","event":"message.user","payload":{"session_id":"main","message_id":"u1"}}""",
                    """{"type":"event","event":"delta.message_done","payload":{"session_id":"main","message_id":"r1","parent_message_id":"u1","display_text":"Four"}}""",
                    """{"type":"event","event":"task.status","payload":{"session_id":"main","parent_message_id":"u1","status":"completed"}}"""
                ).joinToString("\n").toByteArray()
                vm.respond(sub.streamId, 200, rows, false)
                val post = vm.requests.receive()
                check(post.request.path == "/chat/stream" && !post.request.endBody && post.request.body.isEmpty())
                val body = java.io.ByteArrayOutputStream(); var chunks = 0
                while (true) {
                    val part = vm.bodies.receive()
                    check(part.streamId == post.streamId && part.chunk.data.size in 1..16_384)
                    body.write(part.chunk.data); chunks++
                    if (part.chunk.endBody) break
                    check(part.chunk.data.size == 16_384)
                }
                val json = MuseJson.parse(body.toByteArray())!!.jsonObject
                val items = json["items"]!!.jsonArray
                check(items.size == 1 && json["message"] == JsonPrimitive(""))
                val decoded = java.util.Base64.getDecoder().decode(items[0].jsonObject["data_base64"]!!.jsonPrimitive.content)
                check(decoded.contentEquals(wav) && decoded.size == 1_760_044)
                decoded.fill(0); body.reset()
                check(chunks == 144)
                vm.respond(post.streamId, 200, """{"result":{"message_id":"u1","session_id":"main"}}""".toByteArray(), true)
                val result = task.await()
                check(result.result == PttResult.OK_REPLY && result.diagnostics.replyChars == 4)
                check(result.diagnostics.sentChunks == chunks && result.diagnostics.totalChunks == chunks)
                check(s.wav(id) == null && wav.all { it == 0.toByte() })
                check(vm.resets.receive() == sub.streamId)
            } finally { link.close(); runner.cancelAndJoin(); vm.gone.await() }
        } }
    }
    println("PASS: $passed15 v0.15 checks. Synthetic PCM and transport only.")
}
