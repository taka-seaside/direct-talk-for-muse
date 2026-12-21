// Portions translated from Muse Gadget SDK voice_call.py / link_client.py, commit e924c05.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0; see NOTICE.
// Modified 2026-12-19 for Pi Bridge Direct Test.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import java.time.Instant
import java.time.format.DateTimeFormatterBuilder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.*

/** One synthetic call. Never refreshes tokens or stores media, identifiers or response text in diagnostics. */
class VoiceAdmissionProbe(
    private val record: MusePairingRecord,
    private val http: MuseHttp,
    private val sockets: LinkSocketFactory,
    private val appVersion: String,
    private val onEvent: (String) -> Unit = {},
    private val onResult: (Result) -> Unit = {},
    private val endpoints: (MusePairingRecord) -> MuseEndpoints = MuseEndpoints::of,
    private val normalVm: String? = null,
    private val timings: Timings = Timings(),
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val epochMs: () -> Long = System::currentTimeMillis,
    private val audioDriver: VoiceCallDriver? = null,
) {
    data class Timings(
        val fetchMs: Long = 15_000, val bodyMs: Long = 60_000, val readyMs: Long = 35_000,
        val cleanupMs: Long = 10_000, val endMs: Long = 8_000, val drainMs: Long = 2_000,
        val frameMs: Long = 40, val handshakeMs: Long = 20_000,
    )
    data class Result(val admission: Boolean, val endCall: Boolean, val reason: String, val silenceFrames: Int)
    @Volatile private var session: GadgetSession? = null
    private val forcedClosed = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val manualStopped = AtomicBoolean(false)
    @Volatile private var bodyJob: Job? = null
    private val admissionSent = AtomicBoolean(false)
    private val endCallAttempted = AtomicBoolean(false)
    @Volatile var result: Result? = null; private set

    /** Used for network loss / Forget / Quit; no further cleanup request may start after this. */
    fun close() {
        forcedClosed.set(true); bodyJob?.cancel(CancellationException("VOICE_FORCED_STOP")); session?.close()
    }
    fun stop() {
        manualStopped.set(true); audioDriver?.stop(); bodyJob?.cancel(CancellationException("VOICE_MANUAL_STOP"))
    }

    suspend fun run(): Result {
        check(running.compareAndSet(false, true)) { "one-shot probe" }
        val started = epochMs()
        val overallDeadlineMs = monotonicMs() + timings.bodyMs
        val callId = UUID.randomUUID().toString()
        val protocol = VoiceProtocol(callId, monotonicMs, audioDriver)
        if (!manualStopped.get() && !forcedClosed.get()) audioDriver?.initialize(protocol)
        val frames = VoiceFrames()
        // Explicit ownership allows receiver + readLoop to survive caller cancellation for bounded cleanup.
        val workers = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        val transportReady = CompletableDeferred<Boolean>()
        val transportAlive = AtomicBoolean(false)
        var stream: Long? = null
        var reason: VoiceFailure? = null
        var cancellation: CancellationException? = null
        var complete = false
        var endAck = false
        var stage = "fetch"
        var sameVm: Boolean? = null
        var completionReason = "COMPLETE"
        try {
            withTimeout(timings.bodyMs) {
                bodyJob = currentCoroutineContext()[Job]
                if (forcedClosed.get() || manualStopped.get()) throw CancellationException("VOICE_STOPPED")
                stage = "fetch"
                audioDriver?.connectingStep(1)
                val selected = measured("fetch") {
                    val fetched = withTimeoutOrNull(timings.fetchMs) {
                        coroutineScope { protocol.await(async {
                            listOf(http.send(MuseApi.fetchVmsRequest(record, MuseApi.userAgent(appVersion), endpoints(record).apiRoot)))
                        }) }
                    } ?: throw VoiceProtocolException(VoiceFailure.FETCH_TIMEOUT)
                    val reply = fetched.single() ?: throw VoiceProtocolException(VoiceFailure.FETCH_FAILED)
                    onEvent("Voice fetch: HTTP ${reply.status}")
                    if (reply.status == 401) throw VoiceProtocolException(VoiceFailure.TOKEN_EXPIRED)
                    if (reply.status != 200) throw VoiceProtocolException(VoiceFailure.FETCH_FAILED)
                    MuseVmSelector.select(MuseApi.parseVms(reply.body).orEmpty(), record.preferredVmId)
                        ?: throw VoiceProtocolException(VoiceFailure.NO_VM)
                }
                sameVm = normalVm?.let { it == selected.second }
                protocol.check()
                currentCoroutineContext().ensureActive()
                if (forcedClosed.get() || manualStopped.get()) throw CancellationException("VOICE_STOPPED")
                stage = "Noise"
                audioDriver?.connectingStep(2)
                val noiseStart = monotonicMs()
                onEvent("Voice Noise: started")
                val socket = sockets.open(endpoints(record).noiseUrl(selected.second) + "&app_id=hatch-web",
                    MuseApi.noiseHeaders(selected.first.vmAuthToken, MuseApi.userAgent(appVersion)))
                val current = GadgetSession(socket, JsonObject(emptyMap()), { _, _ -> JsonObject(emptyMap()) },
                    registerDevice = false, onTransportReady = { transportReady.complete(true) },
                    // Map the lower-layer labels to fixed strings; never expose its Outcome.reason.
                    onEvent = { label ->
                        if (label == "Noise XX: PASS") onEvent("Voice Noise: PASS")
                        else if (label == "Noise XX: TIMEOUT") onEvent("Voice Noise: TIMEOUT")
                        else if (label.startsWith("Noise XX: failed (HTTP ")) {
                            val status = label.substringAfter("HTTP ").substringBefore(')').toIntOrNull() ?: 0
                            onEvent("Voice Noise: failed HTTP $status")
                        }
                    }, handshakeTimeoutMs = timings.handshakeMs)
                session = current
                if (forcedClosed.get()) { current.close(); throw VoiceProtocolException(VoiceFailure.TRANSPORT_CLOSED) }
                transportAlive.set(true)
                workers.launch {
                    try { current.run() } catch (_: Exception) { /* reason is never logged */ }
                    finally {
                        transportAlive.set(false)
                        transportReady.complete(false)
                        frames.channel.close()
                    }
                }
                if (!protocol.await(transportReady)) throw VoiceProtocolException(VoiceFailure.NOISE_FAILED)
                onEvent("Voice Noise: elapsedMs=${monotonicMs() - noiseStart}")
                stage = "HTTP"
                audioDriver?.connectingStep(3)
                val streamStart = monotonicMs()
                val readyDeadline = streamStart + timings.readyMs
                onEvent("Voice HTTP: started")
                stream = current.openDuplexStream("POST", "/voice/realtime?call_id=$callId",
                    listOf(MuseHeader("Content-Type", "application/x-ndjson; charset=utf-8")), frames::offer)
                    ?: throw VoiceProtocolException(VoiceFailure.STREAM_OPEN)
                // Set before send, including ambiguous failure with possible server side effects (SDK _start).
                admissionSent.set(true)
                sendEvent(current, stream, buildJsonObject {
                    put("type", "hatch.voice.call.start"); put("call_id", callId)
                    put("device", "mcu-wearable"); put("device_id", record.nodeId)
                    put("call_media_type", "audio"); put("proactive_greeting_enabled", false)
                })
                sendEvent(current, stream, buildJsonObject { put("type", "hatch.voice.capability.offer"); put("end_call_stop", 1) })
                workers.launch {
                    try {
                        for (frame in frames.channel) {
                            val response = frame.payload as? MuseServiceFrame.Payload.Response
                            if (response != null) onEvent("Voice HTTP: ${response.response.status} elapsedMs=${monotonicMs() - streamStart}")
                            protocol.frame(frame)
                            if (protocol.ended.isCompleted) break
                        }
                        protocol.finish()
                    } catch (e: VoiceProtocolException) { protocol.fail(e.reason) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { protocol.fail(VoiceFailure.INVALID_EVENT) }
                    finally { protocol.ended.complete(Unit) }
                }
                awaitReadyDeadline(protocol, readyDeadline) {
                    protocol.await(protocol.http)
                    stage = "ready"
                    audioDriver?.connectingStep(4)
                    onEvent("Voice ready: started")
                    protocol.await(protocol.ready)
                }
                onEvent("Voice ready: PASS elapsedMs=${monotonicMs() - streamStart}")
                if (audioDriver == null) {
                    stage = "silence"
                    measured("silence") { sendSilence(current, stream, protocol) }
                    protocol.check()
                    complete = true
                    onEvent("Voice silence: 25/25")
                } else {
                    stage = "audio-init"
                    audioDriver.prepared(protocol)
                    stage = "audio"
                    completionReason = audioDriver.run(current, stream, protocol, overallDeadlineMs)
                    protocol.check()
                    complete = true
                }
            }
        } catch (e: VoiceProtocolException) { reason = e.reason }
        catch (e: TimeoutCancellationException) {
            if (audioDriver != null && stage == "audio" && protocol.ready.isCompleted && protocol.failureReason == null) {
                complete = true; completionReason = "OVERALL_TIMEOUT"
            } else reason = if (stage == "silence" && protocol.held) VoiceFailure.HOLD_TIMEOUT else VoiceFailure.BODY_TIMEOUT
        } catch (e: CancellationException) {
            when {
                forcedClosed.get() -> reason = VoiceFailure.TRANSPORT_CLOSED
                manualStopped.get() && stage == "audio" -> { complete = true; completionReason = "MANUAL_STOP" }
                manualStopped.get() -> reason = VoiceFailure.CANCELLED
                else -> { reason = VoiceFailure.CANCELLED; cancellation = e }
            }
        }
        catch (_: Exception) { reason = if (stage == "Noise") VoiceFailure.NOISE_FAILED else VoiceFailure.SEND_FAILED }
        finally {
            bodyJob = null
            // The independent worker drains END while this coroutine handles ACK.
            val cueFinished = audioDriver?.beginEnding(reason == null && completionReason == "REMOTE_STOP")
            withContext(NonCancellable) {
                val cueWait = async {
                    if (cueFinished == null) true
                    else withTimeoutOrNull(2_500) { cueFinished.await(); true } ?: false
                }
                try {
                    val cleaned = withTimeoutOrNull(timings.cleanupMs) {
                        val current = session
                        if (current != null && admissionSent.get() && endCallAttempted.compareAndSet(false, true)) {
                            val endStart = monotonicMs()
                            onEvent("Voice end: started")
                            var status = 0
                            var ok = false
                            var resultOk = false
                            if (!forcedClosed.get() && transportAlive.get()) {
                                val body = buildJsonObject {
                                    put("call_id", callId)
                                    put("call_started_at", ISO_MILLIS.format(Instant.ofEpochMilli(started)))
                                    put("call_ended_at", ISO_MILLIS.format(Instant.ofEpochMilli(maxOf(epochMs(), started + 1))))
                                    protocol.threadId?.let { put("thread_id", it) }
                                }
                                val reply = current.request("POST", "/voice/end-call", MuseJson.sorted(body).encodeToByteArray(),
                                    headers = listOf(MuseHeader("Content-Type", "application/json")), timeoutMs = timings.endMs)
                                status = reply?.status ?: 0
                                val ack = reply?.let { MuseJson.parseObject(it.body) }
                                ok = ack?.boolean("ok") == true
                                resultOk = ack?.obj("result")?.boolean("ok") == true
                                endAck = status in 200..299 && ok && resultOk
                            }
                            onEvent("Voice end: ${if (endAck) "PASS" else "FAIL ACK_UNCONFIRMED"} httpStatus=$status ok=$ok resultOk=$resultOk elapsedMs=${monotonicMs() - endStart}")
                        } else onEvent("Voice end: NOT_SENT admissionSent=false")
                        // Half-close even when the end-call ACK was invalid; drain does not overwrite that axis.
                        if (current != null && stream != null && !forcedClosed.get() && transportAlive.get()) {
                            val drained = withTimeoutOrNull(timings.drainMs) {
                                current.sendStreamBody(stream, ByteArray(0), endBody = true)
                                protocol.ended.await()
                                true
                            } ?: false
                            onEvent("Voice drain: complete=$drained")
                        }
                        true
                    } ?: false
                    if (!cleaned) onEvent("Voice end: cleanup_timeout")
                } catch (_: Exception) { onEvent("Voice end: cleanup_incomplete") }
                finally {
                    // Both bounded branches join before audio release / service FGS demotion.
                    if (!cueWait.await())
                        onEvent("Voice cue: endTimeout=1")
                    audioDriver?.closeAudio()
                    // Snapshot late/drain failures before intentionally closing the transport.
                    if (reason == null) reason = protocol.failureReason
                    if (frames.overflow.get()) reason = VoiceFailure.CHANNEL_OVERFLOW
                    session?.close()
                    frames.channel.close()
                    workers.cancel()
                    workers.coroutineContext[Job]?.join()
                    session = null
                    val answer = Result(complete && reason == null, endAck, reason?.name ?: completionReason, protocol.sent)
                    result = answer
                    onEvent("Voice metrics: sameVm=${sameVm?.toString() ?: "unknown"} tokenRefreshed=false")
                    protocol.metrics().forEach { onEvent("Voice metrics: $it") }
                    audioDriver?.let { onEvent("Voice audio metrics: ${it.stats()}") }
                    onEvent("Voice Admission: ${if (answer.admission) "PASS" else "FAIL"} reason=${answer.reason} silenceFrames=${answer.silenceFrames}")
                    onEvent("Voice End-call: ${if (endAck) "PASS" else if (admissionSent.get()) "FAIL ACK_UNCONFIRMED" else "NOT_SENT"}")
                    onResult(answer)
                }
            }
        }
        cancellation?.let { throw it }
        return result!!
    }

    private suspend fun sendEvent(session: GadgetSession, sid: Long, event: JsonObject) {
        session.sendStreamBody(sid, (MuseJson.sorted(event) + "\n").encodeToByteArray())
    }

    /** Synthetic driver kept separate from framing/admission; next version can replace this with media. */
    private suspend fun sendSilence(session: GadgetSession, sid: Long, protocol: VoiceProtocol) {
        val start = monotonicMs()
        while (protocol.sent < 25) {
            protocol.check()
            if (protocol.held) {
                select<Unit> {
                    protocol.failure.onAwait { throw VoiceProtocolException(it) }
                    protocol.changed.onReceive { }
                }
                continue
            }
            val event = buildJsonObject {
                put("type", "input_audio_buffer.append"); put("audio", SILENCE)
                put("send_timestamp_ms", epochMs())
            }
            if (session.sendStreamBody(sid, (MuseJson.sorted(event) + "\n").encodeToByteArray(), canSend = protocol::maySend)) {
                protocol.sentFrame()
                delay(timings.frameMs)
            }
        }
        onEvent("Voice metrics: silenceSendElapsedMs=${monotonicMs() - start}")
    }

    private suspend fun <T> measured(stage: String, block: suspend () -> T): T {
        onEvent("Voice $stage: started")
        val start = monotonicMs()
        try { return block() } finally { onEvent("Voice $stage: elapsedMs=${monotonicMs() - start}") }
    }
    private suspend fun <T : Any> awaitReadyDeadline(protocol: VoiceProtocol, deadline: Long, block: suspend () -> T): T {
        val remaining = deadline - monotonicMs()
        if (remaining <= 0) throw VoiceProtocolException(VoiceFailure.READY_TIMEOUT)
        return withTimeoutOrNull(remaining) { block() } ?: run {
            protocol.check()
            throw VoiceProtocolException(VoiceFailure.READY_TIMEOUT)
        }
    }
    companion object {
        private val SILENCE = Base64.getEncoder().encodeToString(ByteArray(1920))
        private val ISO_MILLIS = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    }
}

/** Service action-queue owned slot. A cancelled job stays busy until its NonCancellable cleanup finishes. */
class VoiceTaskOwner {
    var job: Job? = null; private set
    val busy: Boolean get() = job?.isCompleted == false
    fun start(scope: CoroutineScope, paired: Boolean, pairing: Boolean, block: suspend () -> Unit): Boolean {
        if (!paired || pairing || busy) return false
        // Enter the owner cleanup region synchronously, even when Service teardown
        // has cancelled the scope before its dispatcher gets a chance to run.
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
        return true
    }
    suspend fun stop(immediate: Boolean, close: () -> Unit): Boolean {
        val current = job ?: return true
        current.cancel()
        if (immediate) close()
        val done = withTimeoutOrNull(if (immediate) 2_000L else 3_000L) { current.join(); true } ?: false
        if (!done) close()
        return done
    }
}

/** Three-way normal link observation, independent of admission and end-call. No peer IDs. */
class VoiceLinkObservation(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var observed = false
    private var observingUntil = 0L
    private var active = false
    private var baseline = false
    private var lost = false
    private var connected = false
    @Synchronized fun begin(isConnected: Boolean) {
        observed = true; active = true; baseline = isConnected; lost = false; connected = isConnected
    }
    @Synchronized fun connection(isConnected: Boolean) {
        connected = isConnected
        if (baseline && !isConnected && (active || observed && clock() <= observingUntil)) lost = true
    }
    @Synchronized fun finish() { active = false; observingUntil = clock() + 40_000 }
    @Synchronized fun label(): String = when {
        !observed || !baseline -> "未確認（開始時に通常link未接続）"
        lost && connected -> "競合あり要調査（再接続PASS）"
        lost -> "FAIL（切断・再接続未確認）"
        active -> "判定中（接続維持）"
        else -> "PASS（切断なし維持・画面観測）"
    }
}
