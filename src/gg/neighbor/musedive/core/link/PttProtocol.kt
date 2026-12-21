// Portions translated from Muse Gadget SDK link_client.py / muse_turn.py / service.py.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0.
// Reference: e924c05d302b0b39ebefb29e790f4815fe0a1d91 (2026-11-19).
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.UUID
import kotlin.math.*

enum class PttResult { OK_REPLY, OK_EMPTY, PARTIAL_TIMEOUT, PARTIAL_STREAM, NO_REPLY_TIMEOUT,
    NO_REPLY_STREAM, SUBSCRIBE_REJECTED, SUBSCRIBE_TIMEOUT, SEND_REJECTED, SEND_UNKNOWN,
    ACK_INVALID, LINK_LOST, BOUNDS, CANCELLED, INTERNAL }
enum class AckShape { NONE, OK_RESULT, OK_ROOT, NOT_JSON, NOT_OBJECT, NO_IDS }
enum class BoundsKind { NONE, NDJSON_256K, PRE_ACK_COUNT, PRE_ACK_BYTES, REPLY_BYTES, REPLY_MSGS, WAV_2M }
enum class CompletionMode { NONE, SETTLED, QUIET_COMPLETE }
class PttBounds(val kind: BoundsKind) : IllegalArgumentException(kind.name)

/** Only enums and numbers may cross into UI/log diagnostics. No protocol objects or exception messages. */
data class PttDiagnostics(
    val subscribeStatus: Int? = null, val ackStatus: Int? = null, val ackShape: AckShape = AckShape.NONE,
    val boundsKind: BoundsKind = BoundsKind.NONE, val preAckPeakCount: Int = 0, val preAckPeakBytes: Int = 0,
    val sentChunks: Int = 0, val totalChunks: Int = 0, val sendComplete: Boolean = false,
    val subscribeMs: Long = 0, val ackMs: Long = 0, val totalMs: Long = 0,
    val sendMs: Long = 0, val waitMs: Long = 0,
    val completionMode: CompletionMode = CompletionMode.NONE, val ignoredEventCount: Int = 0,
    val eventCount: Int = 0, val statusCount: Int = 0, val messageCount: Int = 0,
    val userCount: Int = 0, val otherCount: Int = 0, val malformed: Int = 0, val nonEvent: Int = 0,
    val replyMessages: Int = 0, val replyChars: Int = 0, val activity: PttActivity = PttActivity.NONE,
)
enum class PttActivity { NONE, working, responding, idle, online, thinking, researching, planning,
    listening, speaking, processing, generating, executing, other;
    companion object { fun of(value: String?) = entries.firstOrNull { it.name == value && it != NONE } ?: if (value.isNullOrEmpty()) NONE else other }
}

/** Contains secret identifiers; deliberately has no generated toString(). */
class PttAck(val objectValue: JsonObject, val ids: Set<String>, val sessionId: String?, val shape: AckShape)
class AckInvalid(val shape: AckShape) : IllegalArgumentException(shape.name)
class PttRejected(val status: Int) : IllegalStateException("SEND_REJECTED")

object PttProtocol {
    const val INLINE_BYTES = 65_536
    const val CHUNK_BYTES = 16_384
    const val MAX_WAV_BYTES = 2 * 1024 * 1024
    const val MAX_EVENT_BYTES = 256 * 1024
    const val TEST_MESSAGE = "PTT疎通テストです。一言だけ返してください。"
    fun headers(subscribe: Boolean = false, requestId: String = UUID.randomUUID().toString()): List<MuseHeader> =
        buildList {
            add(MuseHeader("Content-Type", "application/json"))
            if (subscribe) add(MuseHeader("Accept", "application/x-ndjson"))
            add(MuseHeader("x-request-id", requestId)); add(MuseHeader("x-app-id", "musegadget"))
        }
    fun subscribeBody() = "{}".toByteArray()

    // Step 1 adds the fixed text explicitly; null is the voice-only Step 2 shape.
    fun voiceBody(wav: ByteArray, deviceId: String, message: String? = null): ByteArray {
        if (wav.isEmpty() || wav.size > MAX_WAV_BYTES) throw PttBounds(BoundsKind.WAV_2M)
        val text = message.orEmpty()
        val base64 = Base64.getEncoder().encodeToString(wav)
        fun quoted(s: String) = JsonPrimitive(s).toString()
        val body = StringBuilder(base64.length + text.length * 2 + deviceId.length + 256)
        body.append("{\"message\":").append(quoted(text)).append(",\"device_id\":").append(quoted(deviceId)).append(",\"items\":[")
        if (text.isNotBlank()) body.append("{\"type\":\"text\",\"text\":").append(quoted(text)).append("},")
        body.append("{\"type\":\"file\",\"mime_type\":\"audio/wav\",\"filename\":\"voice_note.wav\",\"data_base64\":\"")
            .append(base64).append("\"}]}")
        return body.toString().toByteArray(Charsets.UTF_8)
    }

    fun acknowledgement(reply: HttpReply): PttAck {
        if (reply.status !in 200..299) throw PttRejected(reply.status)
        val value = MuseJson.parse(reply.body) ?: throw AckInvalid(AckShape.NOT_JSON)
        val obj = value as? JsonObject ?: throw AckInvalid(AckShape.NOT_OBJECT)
        return ackObject(obj)
    }
    fun ackObject(obj: JsonObject): PttAck {
        val nested = obj.containsKey("result")
        val result = (if (nested) obj["result"] else obj) as? JsonObject ?: throw AckInvalid(AckShape.NOT_OBJECT)
        val ids = listOfNotNull(result.string("message_id"), result.string("reply_to_message_id")).filter { it.isNotEmpty() }.toSet()
        if (ids.isEmpty()) throw AckInvalid(AckShape.NO_IDS)
        return PttAck(obj, ids, result.nonEmpty("session_id") ?: obj.nonEmpty("session_id"), if (nested) AckShape.OK_RESULT else AckShape.OK_ROOT)
    }

    fun fixedWav(): ByteArray {
        val samples = 32_000
        val b = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(samples * 2)
        repeat(samples) { n ->
            val fade = minOf(1.0, n / 320.0, (samples - 1 - n) / 320.0)
            b.putShort((sin(2 * PI * 440 * n / 16_000) * 8_000 * fade).roundToInt().toShort())
        }
        return b.array()
    }
}

/** Byte framing before UTF-8 decode; bounded even without LF. Malformed/non-event counters are separate.
 * Runs synchronously in the stream callback; outputs must only enqueue, never suspend. */
class PttNdjson(private val emit: (PttSignal) -> Unit) {
    private val line = ByteArrayOutputStream()
    private var ended = false
    fun feed(bytes: ByteArray) {
        if (ended) return
        for (byte in bytes) {
            if (byte == 10.toByte()) flush() else {
                if (line.size() == PttProtocol.MAX_EVENT_BYTES) throw PttBounds(BoundsKind.NDJSON_256K)
                line.write(byte.toInt())
            }
        }
    }
    fun finish() { if (!ended) { if (line.size() > 0) flush(); ended = true } }
    private fun flush() {
        var bytes = line.toByteArray(); line.reset()
        if (bytes.lastOrNull() == 13.toByte()) bytes = bytes.copyOf(bytes.size - 1)
        val text = try { bytes.decodeToString(throwOnInvalidSequence = true) } catch (_: Exception) {
            emit(PttSignal.Malformed); return
        }
        if (text.isBlank()) return
        val obj = MuseJson.parse(text) as? JsonObject
        if (obj == null) emit(PttSignal.Malformed)
        else if (obj.string("type") != "event") emit(PttSignal.NonEvent)
        else emit(PttSignal.Event(obj))
    }
}

/** Python surrogatepass byte accounting, preserving valid pairs (4 bytes) and lone units (3). */
internal fun textBytes(text: String): Int {
    var n = 0; var i = 0
    while (i < text.length) {
        val c = text[i++]
        n += when {
            c.code < 128 -> 1
            c.code < 2048 -> 2
            c.isHighSurrogate() && i < text.length && text[i].isLowSurrogate() -> { i++; 4 }
            else -> 3
        }
    }
    return n
}
// Matches the reference SDK muse_turn.py MuseTurn.feed pre-ack sum (the named
// _event_text_bytes helper is not present in that local revision): only string
// fields count, including string transcripts; structured transcripts do not.
// The independent 256KiB NDJSON / 64-event limits still bound retained objects.
internal fun eventTextBytes(event: JsonObject): Int = event.obj("payload")?.let { p ->
    listOf("text", "display_text", "content", "transcript").sumOf { textBytes(p.string(it).orEmpty()) }
} ?: 0
internal fun JsonObject.nonEmpty(key: String) = string(key)?.takeIf { it.isNotEmpty() }
internal fun payloadId(event: JsonObject, p: JsonObject) = p.nonEmpty("message_id") ?: event.nonEmpty("message_id") ?: p.nonEmpty("id")
internal fun parentId(p: JsonObject) = p.nonEmpty("reply_to_message_id") ?: p.nonEmpty("parent_message_id")
internal fun eventChat(event: JsonObject, p: JsonObject) = p.nonEmpty("session_id") ?: event.nonEmpty("session_id")
