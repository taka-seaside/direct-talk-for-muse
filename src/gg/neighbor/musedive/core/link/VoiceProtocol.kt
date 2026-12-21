// Portions translated from Muse Gadget SDK voice_call.py / streaming.py, commit e924c05.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0; see NOTICE.
// Modified 2026-12-19 for Pi Bridge Direct Test. No audio capture/playback.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.*

/** Fixed labels only: none of these messages can carry peer data or exception text. */
internal enum class VoiceFailure {
    FETCH_TIMEOUT, FETCH_FAILED, TOKEN_EXPIRED, NO_VM, NOISE_FAILED, STREAM_OPEN,
    HTTP_REJECTED, READY_TIMEOUT, IDENTITY_INVALID, DUPLICATE_SESSION, INVALID_EVENT,
    SESSION_DEAD, PRE_READY_ERROR, AUDIO_FORMAT, AUDIO_TOO_LARGE, AUDIO_BEFORE_READY,
    REMOTE_STOP_INCOMPLETE, LINE_TOO_LARGE, TRUNCATED_LINE, CHANNEL_OVERFLOW,
    STREAM_ENDED, TRANSPORT_CLOSED, BODY_TIMEOUT, HOLD_TIMEOUT, CANCELLED, SEND_FAILED, AUDIO_INIT,
}
internal class VoiceProtocolException(val reason: VoiceFailure) : Exception(reason.name)

/** Nonblocking readLoop ingress. A full queue fails explicitly; sends after normal close are harmless. */
internal class VoiceFrames {
    val channel = Channel<MuseServiceFrame>(64)
    val overflow = AtomicBoolean(false)
    fun offer(frame: MuseServiceFrame) {
        val sent = channel.trySend(frame)
        if (sent.isFailure && !sent.isClosed) {
            overflow.set(true)
            channel.close(VoiceProtocolException(VoiceFailure.CHANNEL_OVERFLOW))
        }
    }
}

/** Byte framing before strict UTF-8 decoding, including the final LF in the 1 MiB bound. */
internal class VoiceNdjson(private val record: (JsonObject) -> Unit) {
    private val pending = ByteArrayOutputStream()
    fun feed(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            var end = offset
            while (end < bytes.size && bytes[end] != 10.toByte()) end++
            val newline = end < bytes.size
            if (newline) end++
            if (pending.size() + end - offset > MAX_LINE_BYTES) throw VoiceProtocolException(VoiceFailure.LINE_TOO_LARGE)
            pending.write(bytes, offset, end - offset)
            offset = end
            if (newline) {
                val text = try { pending.toByteArray().decodeToString(throwOnInvalidSequence = true) }
                    catch (_: Exception) { throw VoiceProtocolException(VoiceFailure.INVALID_EVENT) }
                pending.reset()
                if (text.isNotBlank()) record(MuseJson.parseObject(text) ?: throw VoiceProtocolException(VoiceFailure.INVALID_EVENT))
            }
        }
    }
    fun finish() { if (pending.size() != 0) throw VoiceProtocolException(VoiceFailure.TRUNCATED_LINE) }
    companion object { const val MAX_LINE_BYTES = 1024 * 1024 }
}

/** Protocol state; receiver and sender may run on different threads. Secrets stay private to this object. */
internal class VoiceProtocol(private val callId: String, private val clock: () -> Long, private val media: VoiceCallDriver? = null) {
    val http = CompletableDeferred<Int>()
    val ready = CompletableDeferred<Unit>()
    val failure = CompletableDeferred<VoiceFailure>()
    private val firstFailure = AtomicReference<VoiceFailure?>(null)
    val failureReason: VoiceFailure? get() = firstFailure.get()
    val ended = CompletableDeferred<Unit>()
    val changed = Channel<Unit>(Channel.CONFLATED)
    private val ndjson = VoiceNdjson(::event)
    @Volatile var held = false; private set
    @Volatile var sent = 0; private set
    @Volatile var threadId: String? = null; private set
    private var holdingSince: Long? = null
    private var holdMs = 0L
    private var holdCount = 0
    private var advisory = 0
    private var preSilent = 0
    private var audioCount = 0
    private var audioBytes = 0L
    private var audioMax = 0
    private var unknown = 0
    private val counts = linkedMapOf<String, Int>()
    private var httpSeen = false
    private var remoteStopped = false

    fun fail(reason: VoiceFailure) {
        if (firstFailure.compareAndSet(null, reason)) failure.complete(reason)
        changed.trySend(Unit)
    }
    fun check() { failureReason?.let { throw VoiceProtocolException(it) } }
    fun maySend() = !held && !failure.isCompleted && !ended.isCompleted
    fun sentFrame() { sent++ }

    @Synchronized fun frame(frame: MuseServiceFrame) {
        when (val p = frame.payload) {
            is MuseServiceFrame.Payload.Response -> {
                if (httpSeen) throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
                httpSeen = true
                http.complete(p.response.status)
                if (p.response.status !in 200..299) throw VoiceProtocolException(VoiceFailure.HTTP_REJECTED)
                ndjson.feed(p.response.body)
                if (p.response.endBody) finish()
            }
            is MuseServiceFrame.Payload.Body -> {
                if (!httpSeen) throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
                ndjson.feed(p.chunk.data)
                if (p.chunk.endBody) finish()
            }
            is MuseServiceFrame.Payload.Reset -> finish()
            else -> throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
        }
    }
    @Synchronized fun finish() {
        ndjson.finish()
        ended.complete(Unit)
        if (media == null) {
            if (sent < 25) fail(VoiceFailure.STREAM_ENDED)
        } else if (!ready.isCompleted) fail(VoiceFailure.STREAM_ENDED) else media.remoteStop()
        changed.trySend(Unit)
    }

    private fun event(e: JsonObject) {
        if (remoteStopped) return
        val type = e.string("type") ?: throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
        // Obtain the logging key from the fixed list, never from a peer string.
        val known = KNOWN_TYPES.firstOrNull { it == type }
        if (known == null) unknown++ else counts[known] = (counts[known] ?: 0) + 1
        when (type) {
            "hatch.voice.session" -> {
                if (ready.isCompleted) throw VoiceProtocolException(VoiceFailure.DUPLICATE_SESSION)
                if (e.string("call_id") != callId || e.string("session_id").isNullOrBlank())
                    throw VoiceProtocolException(VoiceFailure.IDENTITY_INVALID)
                val thread = e["thread_id"]
                if (thread != null && thread != JsonNull && e.string("thread_id").isNullOrBlank())
                    throw VoiceProtocolException(VoiceFailure.IDENTITY_INVALID)
                threadId = e.string("thread_id")
                ready.complete(Unit)
            }
            "hatch.voice.switch_input_hold" -> {
                val next = e.boolean("held") ?: throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
                if (next && !held) { holdCount++; holdingSince = clock() }
                if (!next && held) { holdMs += clock() - (holdingSince ?: clock()); holdingSince = null }
                held = next
                changed.trySend(Unit)
            }
            "error" -> {
                val error = e.obj("error") ?: throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
                if (error.string("code") == "session_dead") throw VoiceProtocolException(VoiceFailure.SESSION_DEAD)
                if (!ready.isCompleted) throw VoiceProtocolException(VoiceFailure.PRE_READY_ERROR)
                advisory++ // All nonterminal codes map to one fixed advisory class.
            }
            "conversation.item.added" -> {
                val item = e.obj("item")
                val controlId = item?.string("call_id")
                if (item?.string("type") == "session_control" && controlId != null && controlId.length in 1..128 &&
                    item.string("name")?.trim()?.lowercase() == "stop") {
                    if (media == null) {
                        if (sent < 25) throw VoiceProtocolException(VoiceFailure.REMOTE_STOP_INCOMPLETE)
                    } else {
                        if (!ready.isCompleted) throw VoiceProtocolException(VoiceFailure.REMOTE_STOP_INCOMPLETE)
                        remoteStopped = true; media.remoteStop(); return
                    }
                }
            }
        }
        val validatedAudio = audio(e)
        media?.onEvent(e)
        validatedAudio?.let { pcm ->
            audioCount++; audioBytes += pcm.size; audioMax = maxOf(audioMax, pcm.size)
            if (!ready.isCompleted) {
                if (pcm.any { it != 0.toByte() }) throw VoiceProtocolException(VoiceFailure.AUDIO_BEFORE_READY)
                preSilent++
            } else media?.audio(e, pcm)
        }
    }

    private fun audio(e: JsonObject): ByteArray? {
        val encoded: String? = when (e.string("type")) {
            "continuous_audio_video.delta" -> {
                if (e["audio_delta"] == null || e["audio_delta"] == JsonNull) return null
                val a = e.obj("audio_delta") ?: throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
                if (a["format"] != null && a["format"] != JsonNull) {
                    val f = a.obj("format") ?: throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
                    if ((f["type"] != null && f.string("type") !in listOf("", "audio/pcm")) || f.number("rate") != 24000.0)
                        throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
                }
                if (a["num_channels"] != null && a.number("num_channels") != 1.0)
                    throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
                a.string("audio_frames")
            }
            "response.output_audio.delta", "response.audio.delta" -> e.string("delta")
            else -> return null
        }
        if (encoded == null) throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
        if (encoded.length > ((MAX_AUDIO_BYTES + 2) / 3) * 4) throw VoiceProtocolException(VoiceFailure.AUDIO_TOO_LARGE)
        // java.util.Base64 accepts unpadded data, whereas the SDK's validate=True requires padding.
        if (encoded.length % 4 != 0 || !encoded.matches(BASE64)) throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
        val bytes = try { Base64.getDecoder().decode(encoded) } catch (_: Exception) { throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT) }
        if (bytes.size > MAX_AUDIO_BYTES) throw VoiceProtocolException(VoiceFailure.AUDIO_TOO_LARGE)
        if (bytes.size % 2 != 0) throw VoiceProtocolException(VoiceFailure.AUDIO_FORMAT)
        return bytes // Only transient validation; never persisted, logged or played.
    }

    @Synchronized fun metrics(): List<String> = listOf(
        "hasThreadId=${threadId != null} holdCount=$holdCount holdTotalMs=${holdMs + (holdingSince?.let { clock() - it } ?: 0)} advisoryErrorCount=$advisory preReadySilentDropCount=$preSilent",
        "audioDeltaCount=$audioCount audioTotalBytes=$audioBytes audioMaxEventBytes=$audioMax unknownTypeCount=$unknown",
    ) + counts.map { "type=${it.key} count=${it.value}" }

    suspend fun <T> await(value: Deferred<T>): T {
        check()
        val result = select<T> {
            failure.onAwait { throw VoiceProtocolException(it) }
            value.onAwait { it }
        }
        check()
        return result
    }

    companion object {
        const val MAX_AUDIO_BYTES = 24000 * 2 * 4
        private val BASE64 = Regex("(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?")
        private val KNOWN_TYPES = listOf(
            "hatch.voice.session", "hatch.voice.switch_input_hold", "error", "conversation.item.added",
            "continuous_audio_video.delta", "response.output_audio.delta", "response.audio.delta",
            "hatch.voice.turn_started", "hatch.voice.turn_settled", "hatch.voice.input_suppressed", "input_audio_buffer.speech_started",
            "response.created", "response.done", "response.completed", "response.output_audio_transcript.delta",
            "response.output_audio_transcript.done", "response.audio_transcript.delta", "response.audio_transcript.done",
            "conversation.item.input_audio_transcription.completed",
        )
    }
}
