// Kotlin port of Muse Gadget SDK muse_turn.py, shared-chat path.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0.
// Reference: e924c05d302b0b39ebefb29e790f4815fe0a1d91 (2026-11-19).
// Differences: monotonic Long ms supplied by caller; no owns_chat/ReplayScope/retire,
// follow-up APIs/sets or DETAIL_REPLY_QUIET_S (sets always empty in Step 1).
// Activity text is deliberately discarded; only the allowlisted code leaves the model.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import kotlinx.serialization.json.*

sealed interface TurnEvent
class TurnReply(val messageId: String, val text: String = "", val streamed: String = "",
    val done: Boolean = false, val bound: Boolean = false, val extracted: Boolean = false) : TurnEvent
class TurnStatus(val activity: PttActivity) : TurnEvent
data object TurnFinished : TurnEvent

class MuseTurn(var sessionId: String? = null, initialMs: Long = 0, private val ignoreParentlessUntil: Long = 0) {
    var acknowledged = false; private set
    var busy = false; private set
    var taskFinished = false; private set
    var activity = PttActivity.NONE; private set
    var lastActivity = initialMs; private set
    private var userIds = emptySet<String>()
    private val messages = linkedMapOf<String, TurnReply>()
    val replies: Map<String, TurnReply> get() = messages.toMap()
    private val pending = mutableListOf<JsonObject>()
    private var pendingBytes = 0
    var preAckPeakCount = 0; private set
    var preAckPeakBytes = 0; private set
    var ignoredEventCount = 0; private set
    private val ignored = linkedSetOf<String>()

    fun acknowledge(response: JsonObject, now: Long): List<TurnEvent> {
        val ack = PttProtocol.ackObject(response)
        userIds = ack.ids
        if (sessionId == null) sessionId = ack.sessionId
        acknowledged = true
        val held = pending.toList(); pending.clear(); pendingBytes = 0
        return held.flatMap { feed(it, now) }
    }
    fun feed(event: JsonObject, now: Long): List<TurnEvent> {
        if (event.string("type") != "event") return emptyList()
        val p = event.obj("payload") ?: return emptyList()
        val chat = eventChat(event, p)
        if (chat != null && sessionId != null && chat != sessionId) return drop()
        if (!acknowledged) {
            if (pending.size >= 64) throw PttBounds(BoundsKind.PRE_ACK_COUNT)
            pendingBytes += eventTextBytes(event)
            if (pendingBytes > 65_536) throw PttBounds(BoundsKind.PRE_ACK_BYTES)
            pending.add(event)
            preAckPeakCount = maxOf(preAckPeakCount, pending.size); preAckPeakBytes = maxOf(preAckPeakBytes, pendingBytes)
            return emptyList()
        }
        val name = event.string("event")
        return when (name) {
            "agent.status", "task.status" -> status(name, p, now)
            "delta.message_start", "delta.text_append", "delta.message_done", "message.assistant" -> message(name, event, p, now)
            else -> emptyList()
        }
    }
    fun complete(now: Long) = acknowledged && !busy && messages.values.all { it.done } &&
        (taskFinished || now - lastActivity >= 3_000)
    fun settled(now: Long) = acknowledged && taskFinished && !busy && messages.values.all { it.done } &&
        now - lastActivity >= if (messages.isEmpty()) 3_000 else 1_000
    fun replyText() = messages.values.map { pythonStrip(it.text) }.filter { it.isNotEmpty() }.joinToString("\n\n")
    /** Drop text and correlation references as soon as the terminal consumer takes its copy. */
    fun clearSensitive() { messages.clear(); pending.clear(); pendingBytes = 0; ignored.clear(); userIds = emptySet(); sessionId = null }
    fun abandonReply(id: String) { messages[id]?.let { messages[id] = TurnReply(id, it.text, it.streamed, true, it.bound, it.extracted) } }
    private fun drop(): List<TurnEvent> { ignoredEventCount++; return emptyList() }
    private fun status(name: String, p: JsonObject, now: Long): List<TurnEvent> {
        val parent = parentId(p)
        val reply = p.string("message_id")?.let(messages::get)
        val linked = parent in userIds || messages[parent]?.bound == true
        if (parent != null && !linked) return drop()
        val explicit = linked || reply?.bound == true
        val value = p.string("status")
        val code = p.string("activity_code")
        val terminal = value in TERMINAL
        val wasFinished = taskFinished
        if (name == "task.status" && value != null) taskFinished = terminal
        if (code != null) {
            busy = code !in setOf("", "online", "idle") && code !in TERMINAL
            if (name == "agent.status" && explicit && !taskFinished) activity = PttActivity.of(code)
        } else if (value != null) busy = value !in setOf("", "idle") && !terminal
        if (name == "task.status" && taskFinished) busy = false
        lastActivity = now
        if (name == "agent.status" && explicit && !taskFinished) return listOf(TurnStatus(PttActivity.of(code)))
        return if (taskFinished && !wasFinished) listOf(TurnFinished) else emptyList()
    }
    private fun message(name: String, event: JsonObject, p: JsonObject, now: Long): List<TurnEvent> {
        val id = payloadId(event, p) ?: return emptyList()
        if (p.string("role") == "user") return emptyList()
        val parent = parentId(p)
        var reply = messages[id]
        if (parent != null && parent !in userIds && parent !in messages) {
            if (reply == null) ignore(id)
            return drop()
        }
        if (reply == null) {
            if (id in ignored || (parent == null && now < ignoreParentlessUntil)) { ignore(id); return drop() }
            if (messages.size >= 32) throw PttBounds(BoundsKind.REPLY_MSGS)
            reply = TurnReply(id)
        }
        val bound = if (parent != null) parent in userIds || messages[parent]?.bound == true else reply.bound
        var text = reply.text; var streamed = reply.streamed; var done = reply.done
        var extracted = reply.extracted
        if (name == "delta.text_append" && !done) {
            val delta = stripControls(p.string("text").orEmpty()); text += delta; streamed += delta
            extracted = extracted || p.string("text") != null
        }
        if (name in setOf("delta.message_done", "message.assistant")) {
            val completed = finalReplyText(p, id)?.let(::stripControls)
            // An empty final body is not a deletion of text already received in deltas.
            if (completed != null) {
                if (completed.isNotEmpty() || text.isEmpty()) text = completed
                extracted = true
            }
            if (extracted && (name == "delta.message_done" || p.boolean("display_text_ready") != false)) done = true
        }
        if (textBytes(text) > 65_536 || textBytes(streamed) > 65_536) throw PttBounds(BoundsKind.REPLY_BYTES)
        lastActivity = now
        val updated = TurnReply(id, text, streamed, done, bound, extracted); messages[id] = updated
        return listOf(updated)
    }
    private fun ignore(id: String) { ignored.remove(id); ignored.add(id); if (ignored.size > 256) ignored.remove(ignored.first()) }
    companion object { private val TERMINAL = setOf("completed", "failed", "errored", "cancelled", "canceled") }
}

/** null means unsupported/unextracted; an empty string is a recognized empty body.
 * Empty string transcripts keep their precedence over content, as in the SDK. */
internal fun finalReplyText(p: JsonObject, id: String): String? {
    val display = p.string("display_text")
    if (!display.isNullOrEmpty()) return display
    val transcript = p["transcript"]
    val plain = (transcript as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (plain != null) return plain
    return transcriptText(transcript, id).takeIf { it.isNotEmpty() }
        ?: p.string("content") ?: p.string("text") ?: display
}

internal fun pythonStrip(s: String) = s.trim { it.isWhitespace() || Character.isSpaceChar(it) }
fun stripControls(text: String): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val c = text[i++]
        when {
            c.isHighSurrogate() && i < text.length && text[i].isLowSurrogate() -> { append(c); append(text[i++]) }
            c.isSurrogate() -> Unit
            c == '\t' || c == '\n' || (c.code >= 32 && c.code !in 127..159) -> append(c)
        }
    }
}
fun transcriptText(value: JsonElement?, messageId: String? = null): String {
    if (value is JsonPrimitive && value.isString) return value.content
    val messages = ((value as? JsonObject)?.get("messages") as? JsonArray) ?: return ""
    val last = messages.mapNotNull { it as? JsonObject }.lastOrNull {
        it.string("role") == "assistant" && (messageId == null || it.string("id") == messageId)
    } ?: return ""
    return (last["content"] as? JsonArray)?.mapNotNull { item ->
        (item as? JsonObject)?.takeIf { it.string("type") == "text" }?.string("text")
    }?.joinToString("\n").orEmpty()
}
