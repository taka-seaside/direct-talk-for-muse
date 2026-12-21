// SPDX-License-Identifier: Apache-2.0
// Test seeds: Muse Gadget SDK e924c05d302b0b39ebefb29e790f4815fe0a1d91 (2026-11-19).
// Official 65 test-function mapping is appended below. Parametrizations are expanded here separately.
// Only generated/synthetic payloads and in-memory FakeMuseVm; no token, service or device access.
// Official test-function mapping (34 + 31 = 65; source function counts, not pytest expanded counts):
// test_muse_turn.py:
// test_events_before_the_acknowledgement_are_held_and_returned_in_order
//   PORT -> turn held events replay
// test_acknowledgement_teaches_an_unknown_session
//   PORT -> turn learns session
// test_other_chats_requests_and_event_kinds_are_dropped
//   PORT -> turn learns session / probe multiple messages
// test_parentless_reply_on_a_shared_chat_is_read_but_not_bound
//   PORT -> turn parentless chain
// test_parentless_replies_inside_the_ignore_window_stay_ignored
//   PORT -> turn parentless ignore window
// test_reply_first_seen_answering_another_request_stays_dropped
//   PORT -> turn parentless ignore window
// test_reply_and_status_text_lose_control_characters
//   PORT -> turn sanitize / activity code only (activity_text discarded)
// test_replays_of_an_earlier_turn_never_reach_the_next_one
//   EXCLUDE -> ReplayScope/owns_chat
// test_retired_stop_request_and_idle_events_are_replays
//   EXCLUDE -> ReplayScope/retire
// test_linked_status_is_reported_as_sent_and_unlinked_status_only_marks_busy
//   PORT -> turn busy / parentless status / bound-reply status (raw text intentionally excluded)
// test_side_chat_status_needs_no_parent
//   EXCLUDE -> owns_chat
// test_task_finished_after_the_reply_completes_at_once
//   PORT -> turn task terminal quiet grace
// test_task_finished_before_the_reply_waits_for_late_text
//   PORT -> turn terminal without replies / probe blank terminal
// test_busy_agent_holds_the_turn_open_past_the_quiet_period
//   PORT -> turn busy blocks quiet
// test_side_chat_turn_finishes_when_its_last_running_task_does
//   EXCLUDE -> owns_chat task set
// test_follow_up_without_its_own_reply_stays_open_until_a_later_task_or_long_quiet
//   EXCLUDE -> follow-up API excluded; sets always empty
// test_display_text_waits_for_readiness_and_text_after_done_is_ignored
//   PORT -> turn readiness
// test_completed_message_reads_its_own_text_from_a_structured_transcript
//   PORT -> turn structured transcript
// test_abandoned_reply_counts_as_done
//   PORT -> turn abandoned reply
// test_unusable_acknowledgement_is_rejected
//   PORT -> protocol ack shape NO_IDS; EXCLUDE owns_chat/is_thread variants (Step 1 main only)
// test_held_events_and_reply_text_are_bounded
//   PORT -> preack count and byte limits / reply byte streamed and message limits
// test_transcript_reads_only_assistant_text
//   PORT -> turn structured transcript
// test_shared_chat_unrelated_status_does_not_change_turn
//   PORT -> turn foreign status (16 combinations)
// test_shared_chat_unrelated_status_held_before_ack_is_ignored
//   PORT -> turn foreign held status
// test_shared_chat_parentless_status_keeps_legacy_behavior
//   PORT -> turn parentless status compatibility
// test_shared_chat_status_can_reference_a_bound_reply
//   PORT -> turn bound-reply status
// test_shared_chat_foreign_parent_overrides_a_known_reply_id
//   PORT -> turn known reply foreign parent
// test_shared_chat_unrelated_status_does_not_release_follow_up
//   EXCLUDE -> follow-up API excluded
// test_turn_is_not_complete_before_its_first_acknowledgement
//   PORT -> turn abandoned reply and first ack gates
// test_pending_follow_up_holds_a_finished_turn_open_until_its_own_answer
//   EXCLUDE -> follow-up API excluded
// test_acknowledged_follow_up_completes_on_its_own_replies_not_the_earlier_ones
//   EXCLUDE -> follow-up API excluded
// test_side_chat_pending_follow_up_waits_for_the_follow_up_task
//   EXCLUDE -> owns_chat/follow-up
// test_an_unready_row_for_a_done_reply_does_not_answer_a_follow_up
//   EXCLUDE -> follow-up excluded; readiness itself covered
// test_a_lone_surrogate_held_before_the_acknowledgement_reads_like_one_after_it
//   PORT -> turn sanitize high before after ack
// test_send_and_wait.py:
// test_answer_on_the_main_chat_is_returned_once_muse_finishes
//   PORT -> probe preack completed / transport VM whole probe
// test_reply_to_another_message_is_not_the_answer
//   PORT -> probe multiple messages / reader old answers
// test_an_earlier_answer_still_arriving_is_not_taken_for_this_one
//   PORT -> reader old answers / probe multiple messages
// test_a_reply_naming_the_message_counts_wherever_it_falls
//   PORT -> reader named replies
// test_a_reply_chained_to_a_named_reply_counts_too
//   PORT -> reader parent chain
// test_a_message_in_another_chat_does_not_end_the_answer
//   PORT -> reader other user closes window / other chat
// test_a_message_sent_from_elsewhere_ends_the_answer_but_not_a_reply_under_way
//   PORT -> reader other user closes window but underway continues
// test_a_blank_reply_waits_for_text_that_comes_after_the_task_ends
//   PORT -> probe blank terminal permits reordered late text
// test_a_repeated_seq_is_dropped
//   PORT -> reader low row high live seq and duplicate
// test_a_new_side_chat_is_created_by_the_message_then_followed
//   EXCLUDE -> fresh side-chat 404 exception forbidden for main chat
// test_user_sequence_below_live_sequence_opens_the_answer
//   PORT -> reader low row high live seq (before/after ack)
// test_replayed_user_event_does_not_reopen_an_answer_closed_by_another_user
//   PORT -> reader replay user
// test_existing_side_chat_returns_reply_after_lower_sequence_user_event
//   PORT -> reader low row high live seq (shared-chat equivalent; no own-side-chat API)
// test_an_earlier_message_event_repeated_mid_answer_does_not_end_it
//   PORT -> reader old message cannot close
// test_an_answer_row_below_live_sequence_is_the_reply
//   PORT -> reader assistant row below live sequence
// test_a_stalled_transport_cannot_hold_the_caller_past_its_deadline
//   PORT -> probe upload whole deadline / stubborn cleanup bound
// test_several_answer_messages_are_joined_and_controls_removed
//   PORT -> probe multiple messages
// test_an_unfinished_message_is_not_an_answer_yet
//   PORT -> turn readiness / probe reply timeout partial
// test_no_answer_in_time_says_so_after_the_message_was_acknowledged
//   PORT -> probe reply timeout partial=false
// test_wait_running_out_mid_answer_returns_what_arrived_as_partial
//   PORT -> probe reply timeout partial=true
// test_task_finished_without_text_is_an_empty_answer
//   PORT -> probe empty terminal
// test_refused_subscription_sends_nothing
//   PORT -> probe subscribe rejects (401/403/404/500)
// test_subscription_ending_mid_wait_is_reported
//   PORT -> probe stream ends partial=false
// test_rejected_message_is_returned_as_is
//   PORT -> probe rejected send
// test_answer_over_the_real_session_and_its_subscription
//   PORT -> transport VM subscribe before send whole probe (in-memory only)
// test_waits_on_one_chat_take_turns_and_a_queued_one_gives_up_unsent
//   EXCLUDE -> SDK local service queue excluded; Android rejects concurrent start
// test_a_queued_wait_runs_once_the_earlier_one_is_answered
//   EXCLUDE -> SDK local service queue excluded; no queued posts in Step 1
// test_local_socket_refuses_a_bad_wait
//   EXCLUDE -> SDK local socket API excluded; fixed 180s
// test_cli_prints_the_answer
//   EXCLUDE -> SDK CLI excluded; reply must never be printed
// test_cli_refuses_a_bad_wait_before_sending
//   EXCLUDE -> SDK CLI excluded; fixed deadlines
// test_reply_with_lone_surrogates_reads_the_same_before_and_after_ack
//   PORT -> reader sanitize field (all 4 x before/after; valid UTF16 pairs preserved per section 8)
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64

private fun obj(text: String) = MuseJson.parseObject(text)!!
private fun ack() = obj("""{"result":{"message_id":"u1","session_id":"main"}}""")
private fun event(name: String, id: String? = null, parent: String? = null, chat: String = "main",
    seq: Long? = null, vararg fields: Pair<String, JsonElement>): JsonObject = buildJsonObject {
    put("type", JsonPrimitive("event")); put("event", JsonPrimitive(name))
    if (seq != null) put("seq", JsonPrimitive(seq))
    put("payload", buildJsonObject {
        put("session_id", JsonPrimitive(chat))
        if (id != null) put("message_id", JsonPrimitive(id))
        if (parent != null) put("parent_message_id", JsonPrimitive(parent))
        fields.forEach { (k,v) -> put(k,v) }
    })
}
private fun done(id: String = "r1", text: String = "Four.", parent: String? = "u1") =
    event("delta.message_done", id, parent, fields = arrayOf("display_text" to JsonPrimitive(text)))
private fun delta(text: String, id: String = "r1", parent: String? = "u1") =
    event("delta.text_append", id, parent, fields = arrayOf("text" to JsonPrimitive(text)))
private fun terminal(parent: String? = "u1") = event("task.status", parent = parent, fields = arrayOf("status" to JsonPrimitive("completed")))
private fun note(id: String = "u1", chat: String = "main", seq: Long? = null) = event("message.user", id, chat = chat, seq = seq)
private fun shared() = MuseTurn("main").also { it.acknowledge(ack(), 0) }
private fun bound(block: () -> Unit): BoundsKind = try { block(); error("expected bounds") } catch (e: PttBounds) { e.kind }
private fun ackShape(status: Int, body: String) = try {
    PttProtocol.acknowledgement(HttpReply(status, body.toByteArray())).shape
} catch (e: AckInvalid) { e.shape }

private class FakeTime : PttWait {
    var ms = 0L
    var calls = 0
    var tick: (Long) -> Unit = {}
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        calls++
        repeat(4) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        ms += timeoutMs
        tick(ms)
        yield()
        return events.tryReceive().getOrNull()
    }
}
private open class FakePtt(val clock: FakeTime) : PttTransport {
    var status: Int? = 200
    var response: HttpReply? = HttpReply(200, MuseJson.sorted(ack()).toByteArray())
    var live = true
    var calls = 0
    var closes = 0
    var stallSend = false
    var uploadMs = 0L
    var sendError: Exception? = null
    var subscribeError: Exception? = null
    var preAck: List<PttSignal> = emptyList()
    var callback: (PttSignal) -> Unit = {}
    val order = mutableListOf<String>()
    override suspend fun subscribe(emit: (PttSignal) -> Unit) {
        order.add("subscribe"); callback = emit
        subscribeError?.let { throw it }
        status?.let { emit(PttSignal.Opened(it)) }
        preAck.forEach(emit)
    }
    override suspend fun send(body: ByteArray, progress: (Int,Int,Boolean) -> Unit): HttpReply? {
        calls++; order.add("send")
        check(body.size > 65_536)
        progress(0, 6, false)
        clock.ms += uploadMs
        progress(6, 6, true)
        sendError?.let { throw it }
        if (stallSend) awaitCancellation()
        return response
    }
    override fun alive() = live
    override suspend fun close() { closes++; order.add("close") }
}
private fun signals(vararg events: JsonObject) = events.map { PttSignal.Event(it) }
private suspend fun probe(
    fake: FakePtt, onTick: (PttProbe, Long) -> Unit = { _, _ -> },
    logs: MutableList<String> = mutableListOf(), snapshots: MutableList<PttProbeSnapshot> = mutableListOf(),
): PttProbeSnapshot {
    val p = PttProbe(fake, "synthetic-device", now = { fake.clock.ms }, wait = fake.clock,
        onEvent = logs::add, onSnapshot = snapshots::add)
    fake.clock.tick = { onTick(p,it) }
    return p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE)
}
private suspend fun CoroutineScope.vmSession(socketFactory: ((LinkSocket) -> LinkSocket)? = null,
    block: suspend CoroutineScope.(FakeMuseVm, GadgetSession) -> Unit) {
    val vm = FakeMuseVm(this, behaviour = FakeMuseVm.Behaviour(ackRegister = true))
    val registered = CompletableDeferred<Unit>()
    val s = GadgetSession(socketFactory?.invoke(vm.socket) ?: vm.socket,
        MuseApi.registerParams("fake-device", "0.14"), { _, _ -> LinkResult.error("unsupported") },
        onRegistered = { registered.complete(Unit) })
    val runner = launch { s.run() }
    try { registered.await(); block(vm, s) }
    finally { s.close(); runner.cancelAndJoin(); vm.gone.await() }
}

fun main() = runBlocking {
    // Protocol and framing.
    test("v14 protocol fixed WAV RIFF PCM16 mono 16kHz 2s and fades") {
        val wav = PttProtocol.fixedWav(); val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        check(wav.size == 64_044 && wav.copyOfRange(0,4).decodeToString() == "RIFF")
        check(b.getInt(4) == wav.size - 8 && wav.copyOfRange(8,16).decodeToString() == "WAVEfmt ")
        check(b.getInt(16) == 16 && b.getShort(20).toInt() == 1 && b.getShort(22).toInt() == 1)
        check(b.getInt(24) == 16_000 && b.getInt(28) == 32_000 && b.getShort(34).toInt() == 16)
        check(wav.copyOfRange(36,40).decodeToString() == "data" && b.getInt(40) == 64_000)
        check(b.getShort(44).toInt() == 0 && b.getShort(wav.size-2).toInt() == 0)
        val crossings = (321 until 31679).count { b.getShort(44+2*(it-1)) <= 0 && b.getShort(44+2*it) > 0 }
        check(crossings in 860..865)
    }
    test("v14 protocol JSON item order device and no forbidden keys or Base64 newlines") {
        val wav = PttProtocol.fixedWav()
        val bytes = PttProtocol.voiceBody(wav, "fake-device", PttProtocol.TEST_MESSAGE)
        check(bytes.size > 65_536 && !bytes.contains(10))
        val body = MuseJson.parseObject(bytes)!!; check(body.keys == setOf("message","device_id","items"))
        check(body.string("message") == PttProtocol.TEST_MESSAGE && body.string("device_id") == "fake-device")
        val items = body["items"] as JsonArray
        check(items.size == 2 && (items[0] as JsonObject).string("type") == "text")
        val file = items[1] as JsonObject
        check(file.string("mime_type") == "audio/wav" && file.string("filename") == "voice_note.wav")
        check(Base64.getDecoder().decode(file.string("data_base64")).contentEquals(wav))
    }
    for (message in listOf<String?>(null, "", " \n ")) test("v14 protocol voice-only optional message ${message?.length ?: -1}") {
        val body = MuseJson.parseObject(PttProtocol.voiceBody(byteArrayOf(1), "fake", message))!!
        check(body.string("message") == message.orEmpty())
        check((body["items"] as JsonArray).size == 1)
    }
    for (size in listOf(0, 2*1024*1024+1)) test("v14 protocol WAV bounds $size") {
        check(bound { PttProtocol.voiceBody(ByteArray(size), "fake") } == BoundsKind.WAV_2M)
    }
    test("v14 protocol exact maximum WAV accepted and JSON escaping round trips") {
        val b = MuseJson.parseObject(PttProtocol.voiceBody(ByteArray(2*1024*1024), "fake\"\\", "\n\"日本語"))!!
        check(b.string("device_id") == "fake\"\\" && b.string("message") == "\n\"日本語")
    }
    test("v14 protocol subscribe empty main body and official headers") {
        check(PttProtocol.subscribeBody().decodeToString() == "{}")
        for (subscribe in listOf(false,true)) {
            val h = PttProtocol.headers(subscribe, "fake-request")
            check(h.contains(MuseHeader("x-app-id","musegadget")) && h.contains(MuseHeader("x-request-id","fake-request")))
            check(h.contains(MuseHeader("Content-Type","application/json")))
            check(h.contains(MuseHeader("Accept","application/x-ndjson")) == subscribe)
        }
    }
    for ((body, expected) in listOf(
        "{\"result\":{\"message_id\":\"u1\",\"session_id\":\"main\"}}" to AckShape.OK_RESULT,
        "{\"reply_to_message_id\":\"u1\"}" to AckShape.OK_ROOT,
        "{" to AckShape.NOT_JSON, "[]" to AckShape.NOT_OBJECT,
        "{\"result\":null}" to AckShape.NOT_OBJECT, "{}" to AckShape.NO_IDS,
        "{\"message_id\":17}" to AckShape.NO_IDS, "{\"message_id\":\"\"}" to AckShape.NO_IDS)) {
        test("v14 protocol ack shape $expected ${body.length}") { check(ackShape(200,body) == expected) }
    }
    test("v14 protocol ack both IDs and learned session") {
        val a = PttProtocol.ackObject(obj("""{"message_id":"u1","reply_to_message_id":"u2","session_id":"learned"}"""))
        check(a.ids == setOf("u1","u2") && a.sessionId == "learned")
    }
    for (nested in listOf(false, true)) test("v14 F5 empty session stays unknown and accepts events nested=$nested") {
        val response = obj(if (nested) """{"result":{"message_id":"u1","session_id":""}}"""
            else """{"message_id":"u1","session_id":""}""")
        val reader = ReplyReader(MuseTurn())
        reader.take(done(), 0)
        reader.acknowledge(response, 1)
        check(PttProtocol.ackObject(response).sessionId == null && reader.turn.sessionId == null)
        check(reader.turn.replyText() == "Four.")
        reader.take(done("r2", "Later"), 2)
        check(reader.turn.replies.size == 2)
    }
    test("v14 F5 nested empty session falls back to nonempty root session") {
        val response = obj("""{"result":{"message_id":"u1","session_id":""},"session_id":"main"}""")
        val t = MuseTurn(); t.acknowledge(response, 0)
        check(t.sessionId == "main")
        t.feed(done(), 1)
        t.feed(event("delta.message_done", "wrong", "u1", "side", fields = arrayOf("display_text" to JsonPrimitive("Wrong"))), 2)
        check(t.replyText() == "Four.")
    }
    test("v14 F10 official string-only preack byte accounting excludes structured transcript") {
        val structured = obj("""{"messages":[{"id":"r1","role":"assistant","content":[{"type":"text","text":"Hello"}]}]}""")
        val e = event("message.assistant", "r1", "u1", fields = arrayOf(
            "text" to JsonPrimitive("日"), "display_text" to JsonPrimitive("🎉"),
            "content" to JsonPrimitive("x"), "transcript" to structured))
        check(eventTextBytes(e) == 8)
        val t = MuseTurn(); val reader = ReplyReader(MuseTurn())
        t.feed(e, 0); reader.take(e, 0)
        check(t.preAckPeakBytes == 8 && reader.preAckPeakBytes == 8)
        check(eventTextBytes(event("message.assistant", fields = arrayOf("transcript" to JsonPrimitive("日🎉")))) == 7)
    }
    test("v14 protocol non2xx rejected before JSON parse") {
        try { ackShape(503,"{"); error("expected rejection") } catch (e: PttRejected) { check(e.status == 503) }
    }
    test("v14 NDJSON UTF8 split every byte CRLF blanks malformed nonEvent and EOF") {
        val output = mutableListOf<PttSignal>(); val decoder = PttNdjson(output::add)
        val row = MuseJson.sorted(delta("日本語🎉"))
        val bytes = ("\r\n  \n{bad}\n[]\n{\"type\":\"keepalive\"}\n" + row + "\r\n" + row).toByteArray()
        bytes.forEach { decoder.feed(byteArrayOf(it)) }; decoder.finish(); decoder.finish()
        check(output.count { it is PttSignal.Malformed } == 2 && output.count { it is PttSignal.NonEvent } == 1)
        check(output.filterIsInstance<PttSignal.Event>().map { it.value.obj("payload")!!.string("text") } == listOf("日本語🎉","日本語🎉"))
    }
    test("v14 NDJSON invalid UTF8 counted malformed without text exposure") {
        val output = mutableListOf<PttSignal>(); val d = PttNdjson(output::add)
        d.feed(byteArrayOf(0xff.toByte(),10)); check(output.single() == PttSignal.Malformed)
    }
    test("v14 NDJSON 256KiB boundary and immediate rejection without newline") {
        val d = PttNdjson {}; d.feed(ByteArray(256*1024) { 32 })
        check(bound { d.feed(byteArrayOf(32)) } == BoundsKind.NDJSON_256K)
        val exact = PttNdjson {}; exact.feed(ByteArray(256*1024) { 32 }); exact.feed(byteArrayOf(10)); exact.finish()
    }
    test("v14 subscription first response retains body EOF and reset") {
        val out = mutableListOf<PttSignal>(); val d = PttSubscriptionDecoder(out::add)
        d.take(MuseServiceFrame(1, MuseServiceFrame.Payload.Response(MuseApplicationResponse(200, body = MuseJson.sorted(done()).toByteArray(), endBody = true))))
        check((out[0] as PttSignal.Opened).status == 200 && out[1] is PttSignal.Event && out[2] == PttSignal.End)
        d.take(MuseServiceFrame(1, MuseServiceFrame.Payload.Body(MuseBodyChunk(byteArrayOf(1),true))))
        check(out.size == 3)
    }
    test("v14 subscription non2xx ignores server body and end") {
        val out = mutableListOf<PttSignal>(); val d = PttSubscriptionDecoder(out::add)
        d.take(MuseServiceFrame(1, MuseServiceFrame.Payload.Response(MuseApplicationResponse(403, body = "secret".toByteArray(), endBody = true))))
        check(out.size == 1 && (out.single() as PttSignal.Opened).status == 403)
    }
    // MuseTurn shared-chat semantics.
    test("v14 turn held events replay in order and final replaces deltas") {
        val t = MuseTurn("main")
        check(t.feed(delta("Hel"),0).isEmpty()); t.feed(delta("lo"),0); t.feed(done(text="Hello."),0)
        val all = t.acknowledge(ack(),100).filterIsInstance<TurnReply>()
        check(all.map { it.text } == listOf("Hel","Hello","Hello."))
        check(all.last().streamed == "Hello" && all.last().done && all.last().bound)
        check(t.preAckPeakCount == 3 && t.preAckPeakBytes == 11)
    }
    test("v14 turn learns session and drops wrong chats and kinds") {
        val t = MuseTurn(); t.acknowledge(ack(),0); check(t.sessionId == "main")
        val other = event("delta.message_done","r0","u1","other", fields=arrayOf("content" to JsonPrimitive("No")))
        check(t.feed(other,1).isEmpty())
        check(t.feed(event("message.tool","tool","u1"),1).isEmpty())
        check(t.feed(obj("""{"type":"event","payload":null}"""),1).isEmpty())
        check(t.feed(obj("""{"type":"ack","payload":{}}"""),1).isEmpty())
        check(t.replies.isEmpty())
    }
    test("v14 turn parentless chain read but unbound") {
        val t = shared(); t.feed(done(parent=null),1); t.feed(done("r2","More","r1"),2)
        check(t.replies.size == 2 && t.replies.values.none { it.bound })
    }
    test("v14 turn parentless ignore window and foreign messages stay dropped") {
        val t = MuseTurn("main",ignoreParentlessUntil=60_000); t.acknowledge(ack(),0)
        t.feed(done("stop","Stopped",null),1); t.feed(done("stop","Stopped","u1"),70_000)
        t.feed(delta("wrong","foreign","someone"),2); t.feed(done("foreign","wrong",null),3)
        t.feed(done("mine","Yes"),4); check(t.replies.keys == setOf("mine"))
    }
    for ((name,input,expected) in listOf(
        Triple("C0C1","A\u0000\u0007\u001b\r\u007f\u009fB\t\n","AB\t\n"),
        Triple("emoji","日本🎉語","日本🎉語"), Triple("high","A\ud83cB","AB"),
        Triple("low","A\udf89B","AB"), Triple("reverse","\udf89\ud83c",""))) {
        test("v14 turn sanitize $name before and after ack") {
            for (ackFirst in listOf(false,true)) {
                val t = MuseTurn("main"); if (ackFirst) t.acknowledge(ack(),0)
                t.feed(delta(input),1); if (!ackFirst) t.acknowledge(ack(),2)
                check(t.replies["r1"]!!.text == expected)
            }
        }
    }
    for (field in listOf("text","display_text","content","transcript")) test("v14 reader sanitize field $field before after ack") {
        for (ackFirst in listOf(false,true)) {
            val r = ReplyReader(MuseTurn("main")); if (ackFirst) r.acknowledge(ack(),0)
            r.take(event(if(field=="text") "delta.text_append" else "message.assistant", "r1","u1",
                fields=arrayOf(field to JsonPrimitive("Done 🎉\ud83c"))),1)
            if (!ackFirst) r.acknowledge(ack(),2)
            check(r.turn.replies["r1"]!!.text == "Done 🎉")
        }
    }
    test("v14 turn task terminal quiet grace and unfinished boundaries") {
        val t=shared(); t.feed(event("delta.message_start","r1","u1"),10)
        check(!t.complete(99_000)); t.feed(done(),100)
        check(!t.complete(3099) && t.complete(3100))
        check(t.feed(terminal(),200).single() == TurnFinished && t.complete(200))
        check(!t.settled(1199) && t.settled(1200))
    }
    test("v14 turn terminal without replies uses 3s and blank reply uses 1s") {
        val t = shared(); t.feed(terminal(),100)
        check(!t.settled(3099) && t.settled(3100))
        t.feed(event("delta.message_start","r1","u1"),200)
        check(!t.settled(10_000)); t.feed(done(text=" \n"),300)
        check(t.replyText().isEmpty() && t.replies.size==1 && !t.settled(1299) && t.settled(1300))
    }
    test("v14 turn busy blocks quiet and unknown activity is allowlisted other") {
        val t=shared(); t.feed(done(),0)
        t.feed(event("agent.status",parent="u1",fields=arrayOf("activity_code" to JsonPrimitive("CANARY"),"activity_text" to JsonPrimitive("CANARY"))),1)
        check(t.activity == PttActivity.other && t.busy && !t.complete(60_000))
        t.feed(event("agent.status",parent="u1",fields=arrayOf("activity_code" to JsonPrimitive("idle"))),100)
        check(!t.busy && !t.complete(3099) && t.complete(3100))
    }
    for (parentKey in listOf("reply_to_message_id","parent_message_id")) for (name in listOf("task.status","agent.status"))
        for (state in listOf("running","completed")) for (finished in listOf(false,true)) {
        test("v14 turn foreign status $parentKey $name $state $finished") {
            val t=shared(); t.feed(event("task.status",parent="u1",fields=arrayOf("status" to JsonPrimitive(if(finished) "completed" else "running"))),10)
            val before=listOf(t.busy,t.taskFinished,t.activity,t.lastActivity)
            val p=buildJsonObject { put(parentKey,JsonPrimitive("foreign")); put(if(name=="task.status") "status" else "activity_code",JsonPrimitive(state)) }
            t.feed(buildJsonObject { put("type",JsonPrimitive("event")); put("event",JsonPrimitive(name)); put("payload",p) },20)
            check(listOf(t.busy,t.taskFinished,t.activity,t.lastActivity)==before)
        }
    }
    test("v14 turn foreign held status and known reply foreign parent rejected") {
        val t=MuseTurn("main"); t.feed(event("task.status",parent="u1",fields=arrayOf("status" to JsonPrimitive("running"))),0)
        t.feed(terminal("foreign"),1); t.acknowledge(ack(),2)
        check(t.busy && !t.taskFinished)
        t.feed(done(),3); t.feed(event("task.status","r1","foreign", fields=arrayOf("status" to JsonPrimitive("completed"))),4)
        check(t.busy && !t.taskFinished)
    }
    test("v14 turn parentless status compatibility and bound-reply status") {
        val t=shared(); t.feed(event("task.status",fields=arrayOf("status" to JsonPrimitive("running"))),1)
        check(t.busy); t.feed(done(),2)
        check(t.feed(event("agent.status",parent="r1",fields=arrayOf("activity_code" to JsonPrimitive("working"))),3).single() is TurnStatus)
        t.feed(terminal("r1"),4); check(t.complete(4))
    }
    test("v14 F6 parentless agent status changes busy without exposing activity") {
        val t = shared()
        t.feed(event("agent.status", parent="u1", fields=arrayOf("activity_code" to JsonPrimitive("thinking"))), 1)
        val result = t.feed(event("agent.status", fields=arrayOf("activity_code" to JsonPrimitive("working"))), 2)
        check(result.isEmpty() && t.busy && t.activity == PttActivity.thinking)
        t.feed(event("agent.status", fields=arrayOf("activity_code" to JsonPrimitive("idle"))), 3)
        check(!t.busy && t.activity == PttActivity.thinking)
    }
    test("v14 F6 terminal agent status preserves final activity and empty code is NONE") {
        val t = shared()
        check(PttActivity.of("") == PttActivity.NONE && PttActivity.of(null) == PttActivity.NONE)
        t.feed(event("agent.status", parent="u1", fields=arrayOf("activity_code" to JsonPrimitive("thinking"))), 1)
        t.feed(terminal(), 2)
        check(t.feed(event("agent.status", parent="u1", fields=arrayOf("activity_code" to JsonPrimitive("working"))), 3).isEmpty())
        check(t.activity == PttActivity.thinking)
        val other = shared()
        other.feed(event("agent.status", parent="u1", fields=arrayOf("activity_code" to JsonPrimitive(""))), 1)
        check(!other.busy && other.activity == PttActivity.NONE)
    }
    test("v14 turn readiness and text after done and display precedence") {
        val t=shared()
        t.feed(event("message.assistant","r1","u1",fields=arrayOf("content" to JsonPrimitive("draft"),"display_text_ready" to JsonPrimitive(false))),1)
        check(!t.replies["r1"]!!.done)
        t.feed(event("message.assistant","r1","u1",fields=arrayOf("display_text" to JsonPrimitive("final"),"transcript" to JsonPrimitive("wrong"),"content" to JsonPrimitive("wrong"))),2)
        t.feed(delta("extra"),3); check(t.replies["r1"]!!.text=="final" && t.replies["r1"]!!.done)
    }
    test("v14 turn structured transcript last matching assistant texts only") {
        val transcript = obj("""{"messages":[{"role":"user","id":"r1","content":[{"type":"text","text":"private"}]},{"role":"assistant","id":"r0","content":[{"type":"text","text":"prior"}]},{"role":"assistant","id":"r1","content":[{"type":"text","text":"old"}]},{"role":"assistant","id":"r1","content":[{"type":"text","text":"Hello"},{"type":"image","text":"skip"},{"type":"text","text":"Goodbye"}]}]}""")
        val t=shared(); t.feed(event("delta.message_done","r1","u1",fields=arrayOf("transcript" to transcript,"content" to JsonPrimitive("fallback"))),1)
        check(t.replies["r1"]!!.text=="Hello\nGoodbye" && transcriptText(transcript)=="Hello\nGoodbye")
        check(transcriptText(transcript,"missing")=="")
    }
    test("v14 turn empty transcript string prevents content fallback but invalid structure falls back") {
        val t=shared(); t.feed(event("delta.message_done","r1","u1",fields=arrayOf("transcript" to JsonPrimitive(""),"content" to JsonPrimitive("wrong"))),1)
        t.feed(event("delta.message_done","r2","u1",fields=arrayOf("transcript" to obj("{}"),"content" to JsonPrimitive("fallback"))),2)
        check(t.replies["r1"]!!.text=="" && t.replies["r2"]!!.text=="fallback")
    }
    test("v14 turn abandoned reply counts done and first ack gates completion") {
        val t=MuseTurn("main"); t.feed(delta("partial"),0); t.feed(terminal(),0)
        check(!t.complete(60_000) && !t.settled(60_000)); t.acknowledge(ack(),1)
        check(!t.complete(60_000)); t.abandonReply("r1"); check(t.complete(1))
    }
    for (readerMode in listOf(false,true)) {
        test("v14 preack count and byte limits reader=$readerMode") {
            val t=MuseTurn("main"); val r=ReplyReader(t)
            fun feed(e:JsonObject) { if(readerMode) r.take(e,0) else t.feed(e,0) }
            repeat(64) { feed(event("delta.message_start","r1","u1")) }
            check(bound { feed(done()) }==BoundsKind.PRE_ACK_COUNT)
            val t2=MuseTurn("main"); val r2=ReplyReader(t2)
            fun feed2(e:JsonObject) { if(readerMode) r2.take(e,0) else t2.feed(e,0) }
            feed2(delta("é".repeat(32768)))
            check(bound { feed2(delta("x")) }==BoundsKind.PRE_ACK_BYTES)
        }
    }
    test("v14 turn reply byte streamed and message limits") {
        val t=shared(); t.feed(delta("é".repeat(32768)),0)
        check(bound { t.feed(delta("x"),1) }==BoundsKind.REPLY_BYTES)
        val final=shared(); check(bound { final.feed(done(text="x".repeat(65537)),0) }==BoundsKind.REPLY_BYTES)
        val many=shared(); repeat(32) { many.feed(done("r$it"),0) }
        check(bound { many.feed(done("overflow"),0) }==BoundsKind.REPLY_MSGS)
    }
    test("v14 turn ignored message list capped at 256 with oldest eviction") {
        val t=shared(); repeat(257) { t.feed(done("foreign$it","wrong","other"),0) }
        t.feed(done("foreign1","wrong",null),1); check(t.replies.isEmpty())
        t.feed(done("foreign0","evicted",null),1); check(t.replies.keys==setOf("foreign0"))
    }
    // ReplyReader routing and independent seq counters.
    for (ackFirst in listOf(false,true)) test("v14 reader low row high live seq and duplicate delta ackFirst=$ackFirst") {
        val r=ReplyReader(MuseTurn("main")); if(ackFirst) r.acknowledge(ack(),0)
        r.take(event("task.status",seq=100,fields=arrayOf("status" to JsonPrimitive("running"))),1)
        r.take(note(seq=90),2)
        r.take(event("delta.message_start","r1",seq=101),3)
        val d=event("delta.text_append","r1","r1",seq=102,fields=arrayOf("text" to JsonPrimitive("Four.")))
        r.take(d,4); r.take(d,5); r.take(event("delta.message_done","r1",seq=103),6)
        if(!ackFirst) r.acknowledge(ack(),7)
        check(r.turn.replies["r1"]!!.text=="Four." && r.turn.replies["r1"]!!.done && r.ignoredEventCount==2)
    }
    test("v14 reader other user closes window but underway replies continue and another chat never closes") {
        val r=ReplyReader(MuseTurn("main")); r.acknowledge(ack(),0)
        r.take(note(),1); r.take(event("delta.message_start","r1"),2)
        r.take(note("other","side"),3); check(r.afterNote)
        r.take(note("other"),4); check(!r.afterNote)
        r.take(done("foreign","Wrong",null),5)
        r.take(delta("Four.",parent="r1"),6); r.take(done(parent=null),7)
        check(r.turn.replyText()=="Four." && r.turn.replies.size==1)
    }
    test("v14 reader old answers ignored named replies and parent chain always count") {
        val r=ReplyReader(MuseTurn("main")); r.acknowledge(ack(),0)
        r.take(done("old","Yesterday",null),1); r.take(done(),2); r.take(done("r2","More","r1"),3)
        check(r.turn.replyText()=="Four.\n\nMore")
    }
    test("v14 reader replay user does not reopen closed answer and old message cannot close") {
        val r=ReplyReader(MuseTurn("main")); r.acknowledge(ack(),0)
        r.take(note("old",seq=89),0); r.take(note(seq=90),1)
        r.take(note("old",seq=89),2); check(r.afterNote)
        r.take(note("other",seq=91),3); r.take(note(seq=90),4); check(!r.afterNote)
        r.take(event("message.assistant","app",seq=92,fields=arrayOf("display_text" to JsonPrimitive("Wrong"))),5)
        check(r.turn.replies.isEmpty() && r.ignoredEventCount>=3)
    }
    test("v14 reader assistant row below live sequence and boolean seq not an integer") {
        val r=ReplyReader(MuseTurn("main")); r.acknowledge(ack(),0)
        r.take(event("task.status",seq=1145),1); r.take(note(seq=976),2)
        r.take(event("message.assistant","r1","u1",seq=977,fields=arrayOf("display_text" to JsonPrimitive("Four."))),3)
        r.take(buildJsonObject { delta("x","r2").forEach { (k,v)->put(k,v) }; put("seq",JsonPrimitive(true)) },4)
        check(r.turn.replies["r1"]!!.text=="Four." && r.turn.replies["r2"]!!.text=="x")
    }
    probeChecks()
    chunkChecks()
    uiChecks()
    serviceStateChecks()
}

private suspend fun probeChecks() {
    for (status in listOf(401,403,404,500)) test("v14 probe subscribe rejects $status sends nothing") {
        val f=FakePtt(FakeTime()).apply { this.status=status }
        val s=probe(f); check(s.result==PttResult.SUBSCRIBE_REJECTED && f.calls==0 && f.closes==1)
        check(s.diagnostics.subscribeStatus==status)
    }
    test("v14 probe unopened timeout at 60s sends nothing") {
        val f=FakePtt(FakeTime()).apply { status=null }
        val s=probe(f); check(s.result==PttResult.SUBSCRIBE_TIMEOUT && f.calls==0 && s.elapsedMs==60_000L)
    }
    test("v14 probe ack timeout is 60s after upload and never retries") {
        val f=FakePtt(FakeTime()).apply { uploadMs=45_000; stallSend=true }
        val s=probe(f); check(s.result==PttResult.SEND_UNKNOWN && f.calls==1 && s.elapsedMs==105_000L)
        check(s.diagnostics.sendComplete && s.diagnostics.sentChunks==6 && s.diagnostics.totalChunks==6 && s.diagnostics.ackMs==60_000L)
    }
    test("v14 probe upload whole deadline still 180s from subscription") {
        val f=object: FakePtt(FakeTime()) {
            override suspend fun send(body: ByteArray, progress:(Int,Int,Boolean)->Unit):HttpReply? {
                calls++; progress(1,6,false); awaitCancellation()
            }
        }
        val s=probe(f); check(s.result==PttResult.SEND_UNKNOWN && s.elapsedMs==180_000L && !s.diagnostics.sendComplete)
    }
    test("v14 probe total deadline caps ack wait even after slow upload") {
        val f=FakePtt(FakeTime()).apply { uploadMs=150_000; stallSend=true }
        val s=probe(f); check(s.result==PttResult.SEND_UNKNOWN && s.elapsedMs==180_000L && s.diagnostics.ackMs==30_000L)
    }
    test("v14 probe preack completed answer finishes without waiting for next event") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(note(),done(),terminal()) }
        val snapshots=mutableListOf<PttProbeSnapshot>()
        val s=probe(f,snapshots=snapshots)
        check(s.result==PttResult.OK_REPLY && s.elapsedMs==0L && s.diagnostics.replyChars==5 && s.diagnostics.replyMessages==1)
        check(s.diagnostics.completionMode==CompletionMode.QUIET_COMPLETE && s.diagnostics.preAckPeakCount==3)
        check(f.order==listOf("subscribe","send","close") && snapshots.last().phase==PttPhase.FINISHED)
        check(s.retryAfterMs==2_000L)
    }
    test("v14 probe quiet completion wakes after 3s without further events") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(done()) }
        val s=probe(f); check(s.result==PttResult.OK_REPLY && s.elapsedMs==3_000L)
    }
    test("v14 probe empty terminal uses settled 3s without replies") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(terminal()) }
        val s=probe(f); check(s.result==PttResult.OK_EMPTY && s.elapsedMs==3_000L && s.diagnostics.completionMode==CompletionMode.SETTLED)
    }
    test("v14 probe whitespace-only reply counted but waits 1s then OK_EMPTY") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(done(text="\n \t\u0000"),terminal()) }
        val s=probe(f); check(s.result==PttResult.OK_EMPTY && s.elapsedMs==1_000L && s.diagnostics.replyMessages==1 && s.diagnostics.replyChars==0)
    }
    test("v14 probe blank terminal permits reordered late text") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(done(text=""),terminal()) }
        val s=probe(f,{_,ms-> if(ms==500L) f.callback(PttSignal.Event(done(text="Late"))) })
        check(s.result==PttResult.OK_REPLY && s.diagnostics.replyChars==4 && s.elapsedMs==500L)
    }
    for (partial in listOf(false,true)) test("v14 probe reply timeout partial=$partial") {
        val f=FakePtt(FakeTime()).apply { preAck=if(partial) signals(delta("unfinished")) else emptyList() }
        val s=probe(f); check(s.result==if(partial) PttResult.PARTIAL_TIMEOUT else PttResult.NO_REPLY_TIMEOUT)
        check(s.elapsedMs==180_000L && s.diagnostics.replyChars==if(partial) 10 else 0)
        check(f.clock.calls <= 400) { "F1: excessive polling: ${f.clock.calls}" }
    }
    test("v14 F1 acknowledged busy reply waits 180s with bounded polling") {
        val f = FakePtt(FakeTime()).apply {
            preAck = signals(done(), event("agent.status", parent="u1", fields=arrayOf("activity_code" to JsonPrimitive("working"))))
        }
        val s = probe(f)
        check(s.result == PttResult.PARTIAL_TIMEOUT && s.elapsedMs == 180_000L && f.clock.calls <= 400)
    }
    for (result in listOf(PttResult.OK_REPLY, PttResult.OK_EMPTY, PttResult.SUBSCRIBE_REJECTED,
        PttResult.SEND_REJECTED, PttResult.ACK_INVALID, PttResult.BOUNDS)) {
        test("v14 F3 cleanup link loss preserves conclusive $result") {
            val f = object : FakePtt(FakeTime()) {
                override suspend fun close() { super.close(); live = false }
            }
            when (result) {
                PttResult.OK_REPLY -> f.preAck = signals(done(), terminal())
                PttResult.OK_EMPTY -> f.preAck = signals(terminal())
                PttResult.SUBSCRIBE_REJECTED -> f.status = 403
                PttResult.SEND_REJECTED -> f.response = HttpReply(403, ByteArray(0))
                PttResult.ACK_INVALID -> f.response = HttpReply(200, "{}".toByteArray())
                PttResult.BOUNDS -> f.preAck = listOf(PttSignal.Failure(PttBounds(BoundsKind.NDJSON_256K)))
                else -> error("unexpected case")
            }
            val s = probe(f)
            check(s.result == result && f.closes == 1 && !f.live)
        }
    }
    test("v14 F3 cleanup network callback preserves OK_REPLY") {
        lateinit var p: PttProbe
        val f = object : FakePtt(FakeTime()) {
            override suspend fun close() { super.close(); p.cancel(PttResult.LINK_LOST) }
        }.apply { preAck = signals(done(), terminal()) }
        p = PttProbe(f, "fake", now={ f.clock.ms }, wait=f.clock)
        check(p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE).result == PttResult.OK_REPLY)
    }
    for (partial in listOf(false, true)) test("v14 F3 cleanup link loss still overrides inconclusive stream partial=$partial") {
        val f = object : FakePtt(FakeTime()) {
            override suspend fun close() { super.close(); live = false }
        }.apply { preAck = (if (partial) signals(delta("part")) else emptyList()) + PttSignal.End }
        val s = probe(f)
        check(s.result == PttResult.LINK_LOST && s.diagnostics.replyChars == if (partial) 4 else 0)
    }
    for (partial in listOf(false,true)) test("v14 probe stream ends partial=$partial") {
        val f=FakePtt(FakeTime()).apply { preAck=(if(partial) signals(delta("partial")) else emptyList()) + PttSignal.End }
        val s=probe(f); check(s.result==if(partial) PttResult.PARTIAL_STREAM else PttResult.NO_REPLY_STREAM)
        check(s.diagnostics.replyChars==if(partial) 7 else 0)
    }
    test("v14 probe stream ends terminal done text already complete remains OK_REPLY") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(done(),terminal())+PttSignal.End }
        check(probe(f).result==PttResult.OK_REPLY)
    }
    test("v14 probe stream ends blank within grace is NO_REPLY_STREAM") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(done(text=" \n"),terminal())+PttSignal.End }
        val s=probe(f); check(s.result==PttResult.NO_REPLY_STREAM && s.diagnostics.replyMessages==1)
    }
    test("v14 probe multiple messages control stripping and foreign chats remain excluded") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(
            done("old","Yesterday",null), note(), note("else","side"),
            done("foreign","No","other"), done("r1"," One\u0000. "),done("r2","Two🎉","r1"),terminal()) }
        val s=probe(f); check(s.result==PttResult.OK_REPLY && s.diagnostics.replyMessages==2)
        check(s.diagnostics.replyChars==10 && s.diagnostics.ignoredEventCount>=3)
    }
    for (phase in listOf("open","upload","wait")) test("v14 probe explicit cancel $phase transitions cleanup") {
        val f=FakePtt(FakeTime()).apply { if(phase=="open") status=null; if(phase=="upload") stallSend=true }
        val snapshots=mutableListOf<PttProbeSnapshot>()
        val s=probe(f,{p,ms->if(ms>=500) p.cancel()},snapshots=snapshots)
        check(s.result==PttResult.CANCELLED && f.closes==1 && snapshots.any { it.phase==PttPhase.CANCELLING })
    }
    for (partial in listOf(false,true)) test("v14 probe link loss has cause priority partial=$partial") {
        val f=FakePtt(FakeTime()).apply { if(partial) preAck=signals(delta("part")) }
        val s=probe(f,{p,ms-> if(ms>=500) { f.live=false; p.cancel() } })
        check(s.result==PttResult.LINK_LOST && s.diagnostics.replyChars==if(partial) 4 else 0)
    }
    test("v14 probe explicit network cause wins cancellation even before alive polling") {
        val f=FakePtt(FakeTime())
        val s=probe(f,{p,_->p.cancel(PttResult.LINK_LOST); p.cancel()})
        check(s.result==PttResult.LINK_LOST)
    }
    test("v14 probe rejected send exposes status and no server text") {
        val f=FakePtt(FakeTime()).apply { response=HttpReply(503,"CANARY_SERVER".toByteArray()) }
        val s=probe(f); check(s.result==PttResult.SEND_REJECTED && s.diagnostics.ackStatus==503)
        check(!s.toString().contains("CANARY"))
    }
    for ((body,shape) in listOf("{" to AckShape.NOT_JSON,"[]" to AckShape.NOT_OBJECT,"{}" to AckShape.NO_IDS)) test("v14 probe invalid ack $shape") {
        val f=FakePtt(FakeTime()).apply { response=HttpReply(200,body.toByteArray()) }
        val s=probe(f); check(s.result==PttResult.ACK_INVALID && s.diagnostics.ackShape==shape && f.closes==1)
    }
    test("v14 probe null ack is SEND_UNKNOWN once") {
        val f=FakePtt(FakeTime()).apply { response=null }
        check(probe(f).result==PttResult.SEND_UNKNOWN && f.calls==1)
    }
    test("v14 probe held count bounds closes subscription") {
        val f=FakePtt(FakeTime()).apply { preAck=List(65) { PttSignal.Event(note()) } }
        val s=probe(f); check(s.result==PttResult.BOUNDS && s.diagnostics.boundsKind==BoundsKind.PRE_ACK_COUNT && f.closes==1)
    }
    test("v14 probe NDJSON failure bounds remains classified") {
        val f=FakePtt(FakeTime()).apply { preAck=listOf(PttSignal.Failure(PttBounds(BoundsKind.NDJSON_256K))) }
        val s=probe(f); check(s.result==PttResult.BOUNDS && s.diagnostics.boundsKind==BoundsKind.NDJSON_256K)
    }
    test("v14 probe counts event kinds malformed and nonEvent separately") {
        val f=FakePtt(FakeTime()).apply { preAck=signals(note(),done(),terminal(),event("tool.any")) + listOf(PttSignal.Malformed,PttSignal.NonEvent) }
        val d=probe(f).diagnostics
        check(d.eventCount==4 && d.userCount==1 && d.messageCount==1 && d.statusCount==1 && d.otherCount==1 && d.malformed==1 && d.nonEvent==1)
    }
    test("v14 probe progress ticks once per second even without events") {
        val f=FakePtt(FakeTime()); val snapshots=mutableListOf<PttProbeSnapshot>()
        probe(f,{p,ms->if(ms>=3500) p.cancel()},snapshots=snapshots)
        check(snapshots.filter { it.phase==PttPhase.WAITING }.map { it.elapsedMs }.containsAll(listOf(0L,1000L,2000L,3000L)))
    }
    for (where in listOf("subscribe","send","cleanup","events","ack")) test("v14 CANARY absent from every snapshot UI diagnostic and exception log $where") {
        val canary="CANARY_PRIVATE_147"
        val f=object:FakePtt(FakeTime()) {
            override suspend fun close() { super.close(); if(where=="cleanup") throw IllegalStateException(canary) }
        }
        when(where) {
            "subscribe" -> f.subscribeError=IllegalStateException(canary)
            "send" -> f.sendError=IOException(canary)
            "ack" -> f.response=HttpReply(200,("{\"secret\":\""+canary+"\"").toByteArray())
            else -> {
                f.response=HttpReply(200,("{\"message_id\":\"$canary\",\"session_id\":\"$canary\"}").toByteArray())
                f.preAck=signals(note(canary,canary),event("agent.status",parent=canary,chat=canary,
                    fields=arrayOf("activity_code" to JsonPrimitive(canary),"activity_text" to JsonPrimitive(canary))),
                    event("delta.message_done",canary+"reply",canary,canary,fields=arrayOf("display_text" to JsonPrimitive(canary))),
                    event("task.status",parent=canary,chat=canary,fields=arrayOf("status" to JsonPrimitive("completed"))))
            }
        }
        val logs=mutableListOf<String>(); val snapshots=mutableListOf<PttProbeSnapshot>()
        val s=probe(f,logs=logs,snapshots=snapshots)
        val display=snapshots.flatMap { p-> listOf(p.toString(),p.progressText,UiState.derive(UiInput(paired=true,linkConnected=true,mode=UiMode.PTT,pttProbe=p)).toString()) }+logs
        check(display.none { it.contains(canary) } && !s.toString().contains(canary))
    }
    test("v14 probe stubborn cleanup returns within 2s bound and releases later") {
        val release=CompletableDeferred<Unit>()
        val f=object:FakePtt(FakeTime()) {
            override suspend fun close() { withContext(NonCancellable) { release.await() }; super.close() }
        }.apply { preAck=signals(done(),terminal()) }
        val before=System.nanoTime()
        try { check(probe(f).result==PttResult.OK_REPLY); check((System.nanoTime()-before)/1_000_000 in 1900..3500) }
        finally { release.complete(Unit); yield() }
    }
    test("v14 probe caller cancellation still returns CANCELLED and cleanup") {
        val f=FakePtt(FakeTime()); val closed=CompletableDeferred<Unit>()
        val task=launch {
            val p=PttProbe(f,"fake",wait=PttWait { _,_->awaitCancellation() },onSnapshot={ if(it.phase==PttPhase.FINISHED) closed.complete(Unit) })
            p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE)
        }
        yield(); task.cancelAndJoin(); check(closed.isCompleted && f.closes==1)
    }
}

private suspend fun chunkChecks() {
    for (size in listOf(1, 65_537)) test("v14 F7 chunk internal write timeout returns null without caller cancellation size=$size") {
        var stalled = false
        vmSession({ base -> object : LinkSocket {
            override suspend fun send(bytes: ByteArray) { if (stalled) awaitCancellation(); base.send(bytes) }
            override suspend fun receive() = base.receive()
            override fun close() = base.close()
        } }) { _, s ->
            stalled = true
            check(s.requestChunked("POST", "/upload", ByteArray(size)) == null)
            check(!s.isRegistered && currentCoroutineContext().isActive)
        }
    }
    test("v14 F7 subscribe internal write timeout throws IOException and leaves caller active") {
        var stalled = false
        vmSession({ base -> object : LinkSocket {
            override suspend fun send(bytes: ByteArray) { if (stalled) awaitCancellation(); base.send(bytes) }
            override suspend fun receive() = base.receive()
            override fun close() = base.close()
        } }) { _, s ->
            stalled = true
            try { SessionPttTransport(s) { true }.subscribe {}; error("expected IOException") }
            catch (_: IOException) { check(!s.isRegistered && currentCoroutineContext().isActive) }
        }
    }
    test("v14 F7 probe receives explicit subscription write failure signal") {
        var stalled = false
        vmSession({ base -> object : LinkSocket {
            override suspend fun send(bytes: ByteArray) { if (stalled) awaitCancellation(); base.send(bytes) }
            override suspend fun receive() = base.receive()
            override fun close() = base.close()
        } }) { _, s ->
            stalled = true
            val logs = mutableListOf<String>()
            val p = PttProbe(SessionPttTransport(s) { true }, "fake", onEvent=logs::add)
            check(p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE).result == PttResult.LINK_LOST && logs.contains("PTT: ERROR_IOException"))
        }
    }
    for (subscribe in listOf(false, true)) test("v14 F7 caller cancellation survives shielded write subscribe=$subscribe") {
        var hold = false
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        vmSession({ base -> object : LinkSocket {
            override suspend fun send(bytes: ByteArray) {
                base.send(bytes)
                if (hold) { hold = false; entered.complete(Unit); release.await() }
            }
            override suspend fun receive() = base.receive()
            override fun close() = base.close()
        } }) { vm, s ->
            hold = true
            val transport = SessionPttTransport(s) { true }
            var propagated = false
            val task = launch {
                try {
                    if (subscribe) transport.subscribe {}
                    else s.requestChunked("POST", "/upload", ByteArray(65_537))
                    error("caller cancellation was swallowed")
                } catch (e: CancellationException) { propagated = true; throw e }
            }
            entered.await(); val request = vm.requests.receive()
            task.cancel(); release.complete(Unit); task.join()
            check(propagated && task.isCancelled && s.isRegistered)
            if (subscribe) transport.close()
            check(vm.resets.receive() == request.streamId && vm.resets.tryReceive().isFailure)
            check(vm.bodies.tryReceive().isFailure)
        }
    }
    test("v14 F8 close during subscribe sends exactly one reset across repeated close") {
        var hold = false
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        vmSession({ base -> object : LinkSocket {
            override suspend fun send(bytes: ByteArray) {
                base.send(bytes)
                if (hold) { hold = false; entered.complete(Unit); release.await() }
            }
            override suspend fun receive() = base.receive()
            override fun close() = base.close()
        } }) { vm, s ->
            val transport = SessionPttTransport(s) { true }
            hold = true
            val sub = launch { transport.subscribe {} }
            entered.await(); val request = vm.requests.receive()
            transport.close(); release.complete(Unit); sub.join()
            check(vm.resets.receive() == request.streamId)
            transport.close(); transport.close()
            check(vm.resets.tryReceive().isFailure && s.isRegistered)
        }
    }
    for (size in listOf(65_536,65_537,85_900)) test("v14 chunk VM wire boundary $size response assembly and immediate response registration") {
        vmSession { vm,s ->
            val bytes=ByteArray(size) { (it%251).toByte() }; val progress=mutableListOf<Triple<Int,Int,Boolean>>()
            val request=async { s.requestChunked("POST","/chat/stream",bytes,onProgress={a,b,c->progress.add(Triple(a,b,c))}) }
            val wire=vm.requests.receive(); val got=ByteArrayOutputStream()
            if(size<=65_536) { check(wire.request.endBody); got.write(wire.request.body) }
            else {
                check(!wire.request.endBody && wire.request.body.isEmpty())
                val count=(size+16_383)/16_384
                repeat(count) { i ->
                    val part=vm.bodies.receive(); check(part.streamId==wire.streamId && part.chunk.data.size<=16_384)
                    check(part.chunk.endBody==(i==count-1)); got.write(part.chunk.data)
                }
            }
            check(got.toByteArray().contentEquals(bytes))
            vm.respond(wire.streamId,201,"{\"message".toByteArray())
            vm.body(wire.streamId,"_id\":\"u1\"}".toByteArray(),true)
            val response=request.await()!!; check(response.status==201 && response.body.decodeToString()=="{\"message_id\":\"u1\"}")
            check(progress.first().first==0 && progress.last().third)
            val total=if(size<=65_536) 1 else (size+16_383)/16_384
            check(progress.last()==Triple(total,total,true))
        }
    }
    test("v14 chunk VM immediate rejection after start is retained") {
        vmSession { vm,s ->
            val task=async { s.requestChunked("POST","/upload",ByteArray(65537)) }
            val req=vm.requests.receive(); vm.respond(req.streamId,413,"denied".toByteArray(),true)
            check(task.await()!!.status==413)
        }
    }
    test("v14 chunk VM timeout resets once and session remains usable") {
        vmSession { vm,s ->
            val task=async { s.requestChunked("POST","/upload",ByteArray(65537),timeoutMs=30) }
            val req=vm.requests.receive(); check(task.await()==null && vm.resets.receive()==req.streamId)
            check(vm.resets.tryReceive().isFailure && s.isRegistered)
            val next=async { s.request("GET","/next") }; val r=vm.requests.receive()
            vm.respond(r.streamId,200,endBody=true); check(next.await()!!.status==200)
        }
    }
    test("v14 chunk VM cancellation between chunks stops upload resets once") {
        vmSession { vm,s ->
            val task=launch { s.requestChunked("POST","/upload",ByteArray(100_000),onProgress={sent,_,_-> if(sent==1) cancel()}) }
            val req=vm.requests.receive(); task.join()
            check(vm.resets.receive()==req.streamId)
            val bodies=mutableListOf<FakeMuseVm.StreamBody>()
            while(true) bodies.add(vm.bodies.tryReceive().getOrNull() ?: break)
            check(bodies.size==1 && !bodies.single().chunk.endBody && s.isRegistered && vm.resets.tryReceive().isFailure)
        }
    }
    test("v14 chunk VM control traffic and side response interleave between chunks") {
        vmSession { vm,s ->
            val gate=CompletableDeferred<Unit>()
            var parallel: Deferred<HttpReply?>? = null
            val task=async {
                s.requestChunked("POST","/upload",ByteArray(100_000),onProgress={sent,_,_-> if(sent==1) {
                    // Starts synchronously between two upload batches, proving the wire lock was released.
                    parallel=async(start=CoroutineStart.UNDISPATCHED) { s.request("GET","/parallel") }
                    gate.complete(Unit)
                }})
            }
            val req=vm.requests.receive(); gate.await()
            val invoke=async { vm.invoke("device.guide") }
            val side=vm.requests.receive(); check(side.request.path=="/parallel")
            vm.respond(side.streamId,200,"side".toByteArray(),true)
            check(parallel!!.await()!!.body.decodeToString()=="side" && invoke.await()!!.boolean("ok")==true)
            vm.respond(req.streamId,200,"ack".toByteArray(),true)
            check(task.await()!!.body.decodeToString()=="ack")
        }
    }
    test("v14 chunk VM send IOException closes session after encryption") {
        var failing=false
        vmSession({base->object:LinkSocket {
            override suspend fun send(bytes:ByteArray) { if(failing) throw IOException("CANARY_IO"); base.send(bytes) }
            override suspend fun receive()=base.receive()
            override fun close()=base.close()
        }}) { _,s ->
            failing=true
            check(s.requestChunked("POST","/upload",ByteArray(65537))==null && !s.isRegistered)
        }
    }
    test("v14 chunk VM midupload IOException closes session and stops remaining chunks") {
        var failing=false
        vmSession({base->object:LinkSocket {
            override suspend fun send(bytes:ByteArray) { if(failing) throw IOException("CANARY_IO"); base.send(bytes) }
            override suspend fun receive()=base.receive()
            override fun close()=base.close()
        }}) { vm,s ->
            val task=async { s.requestChunked("POST","/upload",ByteArray(100_000),onProgress={sent,_,_->if(sent==1) failing=true}) }
            vm.requests.receive()
            check(task.await()==null && !s.isRegistered)
            check(vm.bodies.receive().chunk.data.size==16_384)
            check(vm.bodies.tryReceive().isFailure)
        }
    }
    test("v14 chunk VM dropped link while waiting returns null and unregisters") {
        vmSession { vm,s ->
            val task=async { s.requestChunked("POST","/upload",ByteArray(65537)) }
            vm.requests.receive(); vm.hangUp(); check(task.await()==null && !s.isRegistered)
        }
    }
    test("v14 transport VM subscribe before send first response body and whole probe") {
        vmSession { vm,s ->
            val transport=SessionPttTransport(s) { true }
            val p=PttProbe(transport,"fake-device")
            val task=async { p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE) }
            val sub=vm.requests.receive(); check(sub.request.path=="/chat/subscribe" && sub.request.body.decodeToString()=="{}")
            check(vm.requests.tryReceive().isFailure) // No send before first 2xx response.
            val rows=listOf(note(),done(),terminal()).joinToString("\n") { MuseJson.sorted(it) }.toByteArray()
            vm.respond(sub.streamId,200,rows,true)
            val post=vm.requests.receive(); check(post.request.path=="/chat/stream" && !post.request.endBody)
            val body=ByteArrayOutputStream()
            while(true) { val part=vm.bodies.receive(); if(part.streamId!=post.streamId) continue
                body.write(part.chunk.data); if(part.chunk.endBody) break }
            check(body.size()>65536 && (MuseJson.parseObject(body.toByteArray())!!["items"] as JsonArray).size==2)
            vm.respond(post.streamId,200,MuseJson.sorted(ack()).toByteArray(),true)
            val result=task.await(); check(result.result==PttResult.OK_REPLY && result.diagnostics.sentChunks==6)
            check(vm.resets.receive()==sub.streamId)
        }
    }
    test("v14 transport VM non2xx first response never uploads") {
        vmSession { vm,s ->
            val p=PttProbe(SessionPttTransport(s) { true },"fake")
            val task=async { p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE) }; val sub=vm.requests.receive()
            vm.respond(sub.streamId,404,"CANARY".toByteArray(),true)
            check(task.await().result==PttResult.SUBSCRIBE_REJECTED && vm.requests.tryReceive().isFailure)
        }
    }
    test("v14 transport VM reset immediate stream termination and identity loss") {
        vmSession { vm,s ->
            var same=true; val transport=SessionPttTransport(s) { same }
            val out=Channel<PttSignal>(Channel.UNLIMITED)
            transport.subscribe { out.trySend(it) }
            val sub=vm.requests.receive(); vm.respond(sub.streamId,200)
            check(out.receive() is PttSignal.Opened && transport.alive())
            vm.sendFrame(MuseServiceFrame(sub.streamId,MuseServiceFrame.Payload.Reset(MuseReset(MuseResetCode.CANCELLED,"CANARY"))))
            check(out.receive()==PttSignal.End)
            same=false; check(!transport.alive()); transport.close(); transport.close()
            check(vm.resets.receive()==sub.streamId && vm.resets.tryReceive().isFailure)
        }
    }
}

private suspend fun uiChecks() {
    fun ui(p:PttProbeSnapshot=PttProbeSnapshot(), connected:Boolean=true, compact:Boolean=false, now:Long=10_000) =
        UiState.derive(UiInput(paired=true,linkConnected=connected,mode=UiMode.PTT,pttProbe=p,nowMs=now,compact=compact))
    test("v14 UI PTT standby main send disclosure and compact capsule") {
        val u=ui(); check(u.capsuleText=="PTT待機" && u.orbLabel=="録音" && u.orbEnabled)
        check(u.auxText=="タップで録音し、もう一度タップでメインchatへ送信します" && u.surface==Surface.LIGHT)
        check(ui(compact=true).capsuleText=="PTT待機" && ui(compact=true).orbEnabled)
    }
    test("v14 UI PTT disconnected disables orb explicit capsule") {
        val u=ui(connected=false,compact=true); check(u.capsuleText=="PTT未接続" && !u.orbEnabled && u.auxText.contains("通常link未接続"))
        check(!UiState.derive(UiInput(linkConnected=true,mode=UiMode.PTT)).orbEnabled)
    }
    test("v14 F4 PTT standby meta follows link in both layouts") {
        for (compact in listOf(false, true)) {
            check(ui(connected=false, compact=compact).metaText == "通常link 待機")
            check(ui(connected=true, compact=compact).metaText == "通常link 接続済み")
        }
    }
    for (phase in listOf(PttPhase.SUBSCRIBING,PttPhase.SENDING,PttPhase.WAITING,PttPhase.CANCELLING)) test("v14 UI active $phase light all switches locked compact actionable") {
        val u=ui(PttProbeSnapshot(phase,8_000),compact=true)
        check(u.surface==Surface.LIGHT && !u.settingsEnabled && !u.modeSwitchEnabled && !u.autoSwitchEnabled && u.endEnabled)
        check(!u.orbEnabled)
        check(when(phase) { PttPhase.CANCELLING -> u.capsuleText=="中止中…"; PttPhase.WAITING -> u.capsuleText=="返信待ち ・ 00:08"; else -> u.capsuleText=="送信中… (0 KB)" })
    }
    for (r in PttResult.entries) test("v14 UI result mapping $r and cooldown boundary") {
        val p=PttProbeSnapshot(PttPhase.FINISHED,8300,r,PttDiagnostics(replyMessages=1,replyChars=42,totalMs=8300),12000)
        val u=ui(p,compact=true,now=11999); val after=ui(p,compact=true,now=12000)
        val group=when(r) { PttResult.OK_REPLY->"返信が届きました"; PttResult.PARTIAL_STREAM,PttResult.PARTIAL_TIMEOUT->"一部受信"; PttResult.CANCELLED->"中止しました"; PttResult.LINK_LOST->"接続が切れました"; PttResult.SEND_UNKNOWN->"送信できたか不明です"; PttResult.SEND_REJECTED->"送信が拒否されました"; PttResult.SUBSCRIBE_REJECTED,PttResult.SUBSCRIBE_TIMEOUT->"接続できていません"; else->"返信が来ませんでした" }
        check(u.capsuleText.startsWith(group) && !u.orbEnabled && after.orbEnabled)
        check(u.auxText.contains("42文字") && u.auxText.contains("8.3秒"))
        if(r==PttResult.OK_REPLY) check(u.capsuleText=="返信が届きました")
        val disconnected=ui(p,connected=false); check(disconnected.capsuleText=="PTT未接続" && !disconnected.orbEnabled && disconnected.auxText.contains("42文字"))
    }
    test("v14 UI activity maps safe categories and no raw activity text") {
        for (a in PttActivity.entries) {
            val p=PttProbeSnapshot(PttPhase.WAITING,diagnostics=PttDiagnostics(activity=a))
            check(p.progressText in setOf("考えています","作業中","返信生成中","返信待ち"))
        }
    }
    test("v14 UI recreation CALL mode still renders running PTT and locks call") {
        val p=PttProbeSnapshot(PttPhase.WAITING)
        val u=UiState.derive(UiInput(paired=true,mode=UiMode.CALL,pttProbe=p))
        check(u.orbLabel=="返信待ち" && !u.modeSwitchEnabled && u.surface==Surface.LIGHT)
    }
    test("v14 UI pairing blocks PTT start and settings") {
        val u=UiState.derive(UiInput(paired=true,pairingActive=true,linkConnected=true,mode=UiMode.PTT))
        check(!u.orbEnabled && !u.settingsEnabled && !u.autoSwitchEnabled && !u.modeSwitchEnabled)
    }
    val allowed=PttStartConditions(true,true,true,false,false,false,false,false)
    for ((name,blocked) in listOf(
        "unpaired" to allowed.copy(paired=false), "link" to allowed.copy(linkConnected=false),
        "registered" to allowed.copy(registered=false), "voice" to allowed.copy(voiceBusy=true),
        "pairing" to allowed.copy(pairing=true), "double-start" to allowed.copy(probeBusy=true),
        "auto-grace" to allowed.copy(autoGrace=true), "cooldown" to allowed.copy(coolingDown=true))) {
        test("v14 Service start gate $name") { check(allowed.allowed && !blocked.allowed) }
    }
}

private suspend fun serviceStateChecks() {
    test("v14 F2 cancel after FINISHED before owner release preserves result and unlocks UI") {
        val state = MutableStateFlow(PttProbeSnapshot())
        val owner = PttSnapshotOwner(state)
        val f = FakePtt(FakeTime()).apply { preAck = signals(done(), terminal()) }
        val p = PttProbe(f, "fake", now={ f.clock.ms }, wait=f.clock, onSnapshot=owner::publish,
            onEvent={ if (state.value.phase == PttPhase.FINISHED) state.cancelActivePtt() })
        val finished = p.run(PttProtocol.fixedWav(), PttProtocol.TEST_MESSAGE)
        check(state.value == finished && !state.value.active && finished.result == PttResult.OK_REPLY)
        val ui = UiState.derive(UiInput(paired=true, linkConnected=true, mode=UiMode.PTT,
            pttProbe=state.value, nowMs=finished.retryAfterMs))
        check(ui.settingsEnabled && ui.modeSwitchEnabled && ui.autoSwitchEnabled && ui.orbEnabled)
    }
    test("v14 F2 concurrent FINISHED publication wins cancelling CAS retry") {
        val backing = MutableStateFlow(PttProbeSnapshot(PttPhase.WAITING))
        val finished = PttProbeSnapshot(PttPhase.FINISHED, result=PttResult.OK_REPLY, retryAfterMs=2000)
        var interrupted = false
        val state = object : MutableStateFlow<PttProbeSnapshot> by backing {
            override fun compareAndSet(expect: PttProbeSnapshot, update: PttProbeSnapshot): Boolean {
                if (!interrupted) { interrupted = true; backing.value = finished }
                return backing.compareAndSet(expect, update)
            }
        }
        state.cancelActivePtt()
        check(interrupted && state.value == finished)
    }
    test("v14 F2 cancelling updates active phases and preserves IDLE") {
        for (phase in PttPhase.entries) {
            val initial = PttProbeSnapshot(phase)
            val state = MutableStateFlow(initial)
            state.cancelActivePtt()
            check(state.value == if (initial.active) initial.copy(phase=PttPhase.CANCELLING) else initial)
        }
    }
    test("v14 F9 destroy before worker starts clears active state and blocks late publications") {
        val state = MutableStateFlow(PttProbeSnapshot())
        val owner = PttSnapshotOwner(state)
        owner.publish(PttProbeSnapshot(PttPhase.SUBSCRIBING))
        owner.destroy()
        owner.publish(PttProbeSnapshot(PttPhase.WAITING))
        owner.publish(PttProbeSnapshot(PttPhase.FINISHED, result=PttResult.CANCELLED))
        check(state.value == PttProbeSnapshot())
    }
    test("v14 F9 destroy preserves finished result") {
        val finished = PttProbeSnapshot(PttPhase.FINISHED, result=PttResult.OK_REPLY)
        val state = MutableStateFlow(finished)
        PttSnapshotOwner(state).destroy()
        check(state.value == finished)
    }
    for (first in PttStartReservation.Owner.entries) test("v14 F9 start reservation rejects opposite before promotion first=$first") {
        val gate = PttStartReservation()
        val other = PttStartReservation.Owner.entries.single { it != first }
        check(gate.reserve(first) { true })
        var checked = false
        check(!gate.reserve(other) { checked = true; true } && !checked)
        gate.release(other)
        check(!gate.reserve(other) { true })
        gate.release(first)
        check(!gate.reserve(other) { false })
        check(gate.reserve(other) { true })
    }
    test("v14 F9 simultaneous voice and PTT reserve only one start") {
        val gate = PttStartReservation(); val go = CompletableDeferred<Unit>()
        val tasks = PttStartReservation.Owner.entries.map { candidate -> async(Dispatchers.Default) {
            go.await(); gate.reserve(candidate) { true }
        } }
        go.complete(Unit)
        check(tasks.awaitAll().count { it } == 1)
    }
    test("v14 F9 cooldown early wake waits to shared UI and Service deadline") {
        val finished = PttProbeSnapshot(PttPhase.FINISHED, result=PttResult.OK_REPLY, retryAfterMs=2000)
        val state = MutableStateFlow(finished); var now = 0L; val waits = mutableListOf<Long>()
        state.releasePttCooldown(2000, { now }) { ms ->
            check(state.value.retryAfterMs == 2000L)
            val ui = UiState.derive(UiInput(paired=true, linkConnected=true, mode=UiMode.PTT, pttProbe=state.value, nowMs=now))
            check(!ui.orbEnabled)
            waits.add(ms); now += if (waits.size == 1) ms - 1 else ms
        }
        check(waits == listOf(2000L, 1L) && now == 2000L && state.value == finished.copy(retryAfterMs=0))
    }
    test("v14 F2 F9 old cooldown cannot overwrite active or newer result") {
        for (initial in listOf(PttProbeSnapshot(PttPhase.WAITING),
            PttProbeSnapshot(PttPhase.FINISHED, result=PttResult.OK_REPLY, retryAfterMs=4000), PttProbeSnapshot())) {
            val state = MutableStateFlow(initial)
            state.releasePttCooldown(2000, { 2000 }) { error("unexpected wait") }
            check(state.value == initial)
        }
    }
}
