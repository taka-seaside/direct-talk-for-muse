// Adapted from Muse Gadget SDK service.py send_and_wait.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0.
// Reference: e924c05d302b0b39ebefb29e790f4815fe0a1d91 (2026-11-19).
// Differences: main chat only (404 never sends); explicit safe diagnostics, injected
// monotonic ms/wait, 180s total, open/ack 60s, link polling, explicit cancellation.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.JsonObject

sealed interface PttSignal {
    class Opened(val status: Int) : PttSignal
    class Event(val value: JsonObject) : PttSignal
    class Upload(val sent: Int, val total: Int, val complete: Boolean, val atMs: Long) : PttSignal
    class Ack(val reply: HttpReply?) : PttSignal
    class Failure(val exception: Exception) : PttSignal
    data object End : PttSignal
    data object Malformed : PttSignal
    data object NonEvent : PttSignal
    data object Wake : PttSignal
}
interface PttTransport {
    /** Returns after registering the callback; Opened is emitted only on the first HTTP response. */
    suspend fun subscribe(emit: (PttSignal) -> Unit)
    /** Borrows body until return/throw; implementations must not retain it afterwards. */
    suspend fun send(body: ByteArray, progress: (sent: Int, total: Int, complete: Boolean) -> Unit): HttpReply?
    fun alive(): Boolean
    suspend fun close()
}
fun interface PttWait {
    suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal?
}

class PttProbe(
    private val transport: PttTransport,
    private val deviceId: String,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wait: PttWait = PttWait { events, ms -> withTimeoutOrNull(ms) { events.receive() } },
    private val onSnapshot: (PttProbeSnapshot) -> Unit = {},
    private val onEvent: (String) -> Unit = {},
    // Synchronous, terminal-only handoff. Neither snapshots nor event strings contain text.
    private val onReply: (PttResult, String) -> Unit = { _, _ -> },
) {
    private val events = Channel<PttSignal>(Channel.UNLIMITED)
    @Volatile private var stopReason: PttResult? = null
    @Volatile var snapshot = PttProbeSnapshot(); private set
    @Synchronized fun cancel(reason: PttResult = PttResult.CANCELLED) {
        require(reason == PttResult.CANCELLED || reason == PttResult.LINK_LOST)
        if (stopReason != PttResult.LINK_LOST) stopReason = reason
        events.trySend(PttSignal.Wake)
    }
    suspend fun run(wav: ByteArray, message: String? = null,
        onAcknowledged: () -> Unit = {}): PttProbeSnapshot = runWithWav({ wav }, message, onAcknowledged)

    /** Product caller supplies a lookup, so the suspended reply wait never captures a WAV reference. */
    suspend fun runWithWav(wav: () -> ByteArray, message: String? = null,
        onAcknowledged: () -> Unit = {}): PttProbeSnapshot {
        val started = now()
        val deadline = started + 180_000
        val reader = ReplyReader(MuseTurn(initialMs = started))
        val turn = reader.turn
        var phase = PttPhase.SUBSCRIBING
        var diagnostics = PttDiagnostics()
        var opened = false
        var ended = false
        var sentAt: Long? = null
        var sendingAt: Long? = null
        var acknowledgedAt: Long? = null
        var lastPublished = Long.MIN_VALUE
        var classification: PttResult? = null
        // These tasks intentionally have no caller Job parent: cancellation-resistant transport cleanup
        // cannot force structured coroutineScope to wait indefinitely. All are cancelled/joined below.
        val workerJob = SupervisorJob()
        val workers = CoroutineScope(currentCoroutineContext().minusKey(Job) + workerJob)
        val jobs = mutableListOf<Job>()
        fun enqueue(signal: PttSignal) { events.trySend(signal) }
        fun metrics(): PttDiagnostics {
            val text = turn.replyText()
            return diagnostics.copy(sendMs = if (acknowledgedAt != null) diagnostics.sendMs else sendingAt?.let { (now() - it).coerceAtLeast(0) } ?: 0,
                waitMs = acknowledgedAt?.let { (now() - it).coerceAtLeast(0) } ?: 0, totalMs = (now() - started).coerceAtLeast(0),
                subscribeMs = if (diagnostics.subscribeStatus == null) (now() - started).coerceAtLeast(0) else diagnostics.subscribeMs,
                ackMs = if (diagnostics.ackStatus != null) diagnostics.ackMs else sentAt?.let { (now() - it).coerceAtLeast(0) } ?: 0,
                preAckPeakCount = maxOf(reader.preAckPeakCount, turn.preAckPeakCount),
                preAckPeakBytes = maxOf(reader.preAckPeakBytes, turn.preAckPeakBytes),
                ignoredEventCount = reader.ignoredEventCount + turn.ignoredEventCount,
                replyMessages = turn.replies.size, replyChars = text.codePointCount(0, text.length), activity = turn.activity)
        }
        fun publish(force: Boolean = false) {
            if (force || lastPublished == Long.MIN_VALUE || now() - lastPublished >= 1_000) {
                lastPublished = now()
                snapshot = PttProbeSnapshot(phase, (now() - started).coerceAtLeast(0), diagnostics = metrics())
                onSnapshot(snapshot)
            }
        }
        fun failure(e: Exception): PttResult {
            onEvent("PTT: ERROR_${e.javaClass.simpleName}") // Never e.message, toString or stack trace.
            return when (e) {
                is PttBounds -> { diagnostics = diagnostics.copy(boundsKind = e.kind); PttResult.BOUNDS }
                is AckInvalid -> { diagnostics = diagnostics.copy(ackShape = e.shape); PttResult.ACK_INVALID }
                is PttRejected -> PttResult.SEND_REJECTED
                else -> if (!transport.alive()) PttResult.LINK_LOST else PttResult.INTERNAL
            }
        }
        try {
            publish(true)
            jobs += workers.launch {
                try { transport.subscribe(::enqueue) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { enqueue(PttSignal.Failure(e)) }
            }
            while (classification == null) {
                currentCoroutineContext().ensureActive()
                val time = now()
                // A lost link takes precedence even when partial replies or a cancellation are pending.
                if (!transport.alive() || stopReason == PttResult.LINK_LOST) { classification = PttResult.LINK_LOST; break }
                if (stopReason != null) { classification = stopReason; break }
                if (turn.acknowledged && (turn.settled(time) || (turn.replyText().isNotEmpty() && turn.complete(time)))) {
                    diagnostics = diagnostics.copy(completionMode = if (turn.settled(time)) CompletionMode.SETTLED else CompletionMode.QUIET_COMPLETE)
                    classification = if (turn.replyText().isEmpty()) PttResult.OK_EMPTY else PttResult.OK_REPLY
                    break
                }
                if (time >= deadline) {
                    classification = when {
                        !opened -> PttResult.SUBSCRIBE_TIMEOUT
                        !turn.acknowledged -> PttResult.SEND_UNKNOWN
                        turn.replyText().isNotEmpty() -> PttResult.PARTIAL_TIMEOUT
                        else -> PttResult.NO_REPLY_TIMEOUT
                    }; break
                }
                if (!opened && time - started >= 60_000) { classification = PttResult.SUBSCRIBE_TIMEOUT; break }
                if (opened && !turn.acknowledged && sentAt?.let { time - it >= 60_000 } == true) {
                    classification = PttResult.SEND_UNKNOWN; break
                }
                if (ended && turn.acknowledged) {
                    classification = if (turn.replyText().isEmpty()) PttResult.NO_REPLY_STREAM else PttResult.PARTIAL_STREAM; break
                }
                if (ended && !opened) { classification = PttResult.NO_REPLY_STREAM; break }
                publish()
                val nextDeadline = minOf(deadline, if (!opened) started + 60_000
                    else if (!turn.acknowledged && sentAt != null) sentAt + 60_000 else deadline)
                val signal = wait.next(events, minOf(500, (nextDeadline - time).coerceAtLeast(1))) ?: continue
                when (signal) {
                    is PttSignal.Opened -> {
                        if (opened) continue
                        diagnostics = diagnostics.copy(subscribeStatus = signal.status, subscribeMs = now() - started)
                        if (signal.status !in 200..299) { classification = PttResult.SUBSCRIBE_REJECTED; continue }
                        opened = true; phase = PttPhase.SENDING; sendingAt = now(); publish(true)
                        if (stopReason != null) continue
                        jobs += workers.launch {
                            var body: ByteArray? = null
                            try {
                                if (stopReason != null) return@launch
                                val payload = PttProtocol.voiceBody(wav(), deviceId, message)
                                body = payload
                                val reply = transport.send(payload) { sent, total, complete -> enqueue(PttSignal.Upload(sent, total, complete, now())) }
                                enqueue(PttSignal.Ack(reply))
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { enqueue(PttSignal.Failure(e)) }
                            finally { body?.fill(0) }
                        }
                    }
                    is PttSignal.Upload -> {
                        diagnostics = diagnostics.copy(sentChunks = signal.sent, totalChunks = signal.total, sendComplete = signal.complete)
                        if (signal.complete && sentAt == null) sentAt = signal.atMs
                    }
                    is PttSignal.Ack -> {
                        val reply = signal.reply
                        if (reply == null) { classification = if (transport.alive()) PttResult.SEND_UNKNOWN else PttResult.LINK_LOST; continue }
                        diagnostics = diagnostics.copy(ackStatus = reply.status, ackMs = now() - (sentAt ?: sendingAt ?: now()))
                        val ack = PttProtocol.acknowledgement(reply)
                        diagnostics = diagnostics.copy(ackShape = ack.shape)
                        acknowledgedAt = now()
                        diagnostics = diagnostics.copy(sendMs = now() - (sendingAt ?: now()))
                        // Acceptance is conclusive even if replaying held reply events hits a bound.
                        onAcknowledged()
                        reader.acknowledge(ack.objectValue, now())
                        phase = PttPhase.WAITING; publish(true)
                    }
                    is PttSignal.Event -> {
                        val name = signal.value.string("event").orEmpty()
                        diagnostics = diagnostics.copy(eventCount = diagnostics.eventCount + 1,
                            statusCount = diagnostics.statusCount + if (name in setOf("agent.status", "task.status")) 1 else 0,
                            userCount = diagnostics.userCount + if (name == "message.user") 1 else 0,
                            messageCount = diagnostics.messageCount + if (name in setOf("message.assistant", "delta.message_start", "delta.text_append", "delta.message_done")) 1 else 0,
                            otherCount = diagnostics.otherCount + if (name !in setOf("agent.status", "task.status", "message.user", "message.assistant", "delta.message_start", "delta.text_append", "delta.message_done")) 1 else 0)
                        reader.take(signal.value, now())
                    }
                    is PttSignal.Failure -> { classification = failure(signal.exception) }
                    PttSignal.Malformed -> diagnostics = diagnostics.copy(malformed = diagnostics.malformed + 1)
                    PttSignal.NonEvent -> diagnostics = diagnostics.copy(nonEvent = diagnostics.nonEvent + 1)
                    PttSignal.End -> ended = true
                    PttSignal.Wake -> Unit
                }
            }
        } catch (e: CancellationException) {
            classification = if (!transport.alive() || stopReason == PttResult.LINK_LOST) PttResult.LINK_LOST else PttResult.CANCELLED
        } catch (e: Exception) { classification = failure(e) }
        finally {
            if (classification == PttResult.CANCELLED || stopReason != null) phase = PttPhase.CANCELLING
            publish(true)
            jobs.forEach { it.cancel() }
            val cleanup = workers.launch { try { transport.close() } catch (_: Exception) { onEvent("PTT: CLEANUP_FAILED") } }
            withContext(NonCancellable) { withTimeoutOrNull(2_000) { jobs.forEach { it.join() }; cleanup.join() } }
            workerJob.cancel()
            events.close()
        }
        // Cleanup may itself lose the link; preserve an already conclusive outcome.
        if (classification !in setOf(PttResult.OK_REPLY, PttResult.OK_EMPTY, PttResult.SUBSCRIBE_REJECTED,
                PttResult.SEND_REJECTED, PttResult.ACK_INVALID, PttResult.BOUNDS) &&
            (!transport.alive() || stopReason == PttResult.LINK_LOST)) classification = PttResult.LINK_LOST
        diagnostics = metrics()
        snapshot = PttProbeSnapshot(PttPhase.FINISHED, diagnostics.totalMs, classification ?: PttResult.INTERNAL,
            diagnostics, now() + 2_000)
        onSnapshot(snapshot)
        onEvent("PTT: ${snapshot.result} $diagnostics")
        try {
            val text = if (snapshot.result in PttRecordingSession.SPEAKABLE) turn.replyText() else ""
            reader.clearSensitive()
            while (events.tryReceive().isSuccess) { /* Drop queued protocol payloads. */ }
            onReply(snapshot.result ?: PttResult.INTERNAL, text)
        } finally { reader.clearSensitive() }
        return snapshot
    }
}
