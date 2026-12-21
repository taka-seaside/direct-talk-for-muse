// Kotlin port of Muse Gadget SDK service.py _ReplyReader.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0.
// Reference: e924c05d302b0b39ebefb29e790f4815fe0a1d91 (2026-11-19).
// Differences: caller supplies monotonic ms; no fresh side-chat exception or follow-up APIs.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import kotlinx.serialization.json.*

class ReplyReader(val turn: MuseTurn) {
    private var userIds: Set<String>? = null
    var afterNote = false; private set
    private var lastSeq = 0L
    private var lastRowSeq = 0L
    private val held = mutableListOf<JsonObject>()
    private var heldBytes = 0
    var preAckPeakCount = 0; private set
    var preAckPeakBytes = 0; private set
    var ignoredEventCount = 0; private set
    fun take(event: JsonObject, now: Long) {
        val seq = (event["seq"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        if (seq != null) {
            val row = event.string("event") in setOf("message.user", "message.assistant")
            if (seq <= if (row) lastRowSeq else lastSeq) { ignoredEventCount++; return }
            if (row) lastRowSeq = seq else lastSeq = seq
        }
        if (userIds == null) {
            if (held.size >= 64) throw PttBounds(BoundsKind.PRE_ACK_COUNT)
            heldBytes += eventTextBytes(event)
            if (heldBytes > 65_536) throw PttBounds(BoundsKind.PRE_ACK_BYTES)
            held.add(event)
            preAckPeakCount = maxOf(preAckPeakCount, held.size); preAckPeakBytes = maxOf(preAckPeakBytes, heldBytes)
        } else route(event, now)
    }
    fun acknowledge(response: JsonObject, now: Long) {
        turn.acknowledge(response, now)
        userIds = PttProtocol.ackObject(response).ids
        afterNote = false
        val events = held.toList(); held.clear(); heldBytes = 0
        events.forEach { route(it, now) }
    }
    fun clearSensitive() { held.clear(); heldBytes = 0; userIds = null; turn.clearSensitive() }
    private fun route(event: JsonObject, now: Long) {
        val p = event.obj("payload") ?: return
        if (event.string("type") != "event") return
        val chat = eventChat(event, p)
        if (chat != null && turn.sessionId != null && chat != turn.sessionId) { ignoredEventCount++; return }
        val id = payloadId(event, p)
        if (event.string("event") == "message.user") {
            afterNote = id in userIds.orEmpty()
            if (!afterNote) ignoredEventCount++
            return
        }
        val parent = parentId(p)
        if (afterNote || parent in userIds.orEmpty() || id in turn.replies || parent in turn.replies) turn.feed(event, now)
        else ignoredEventCount++
    }
}
