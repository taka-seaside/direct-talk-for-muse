// SPDX-License-Identifier: Apache-2.0
// Synthetic events, fake engines and deterministic time only.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import gg.neighbor.musedive.core.pairing.PairingNotificationDrain
import gg.neighbor.musedive.core.tts.*
import gg.neighbor.musedive.core.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.*
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private var passed43 = 0
private suspend fun v43(name: String, run: suspend () -> Unit) {
    run(); passed43++; println("PASS v43 $name")
}
private fun json43(text: String) = MuseJson.parseObject(text.encodeToByteArray())!!
private fun reply43(name: String = "message.assistant", fields: String = "", parent: String = "u", chat: String = "main") =
    json43("""{"type":"event","event":"$name","payload":{"id":"r","parent_message_id":"$parent","session_id":"$chat"$fields}}""")
private val ack43 get() = json43("""{"message_id":"u","session_id":"main"}""")
private fun created43(id: String, item: String? = null) = v6event("response.created") {
    put("response", buildJsonObject { put("id", id); item?.let { put("item_id", it) } })
}

private class Wait43 : PttWait {
    var now = 0L
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        repeat(8) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        now += timeoutMs
        return events.tryReceive().getOrNull()
    }
}
private suspend fun probe43(events: List<JsonObject>): Pair<PttProbeSnapshot, String> {
    val wait = Wait43()
    var reply = ""
    val transport = object : PttTransport {
        lateinit var emit: (PttSignal) -> Unit
        override suspend fun subscribe(emit: (PttSignal) -> Unit) { this.emit = emit; emit(PttSignal.Opened(200)) }
        override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply {
            events.forEach { emit(PttSignal.Event(it)) }
            emit(PttSignal.Event(json43("""{"type":"event","event":"task.status","payload":{"parent_message_id":"u","status":"completed"}}""")))
            return HttpReply(200, ack43.toString().encodeToByteArray())
        }
        override fun alive() = true
        override suspend fun close() {}
    }
    val probe = PttProbe(transport, "synthetic", { wait.now }, wait, onReply = { _, text -> reply = text })
    return probe.run(byteArrayOf(1)) to reply
}

private class Tts43 {
    val clock = VoiceTestClock()
    val scope = CoroutineScope(SupervisorJob() + clock)
    val ids = mutableListOf<String>()
    var flushes = 0
    val outcomes = mutableListOf<TtsOutcome>()
    val queue = TtsPlaybackQueue({ clock.now }, { _, id -> ids.add(id); true }, { flushes++ }, { it() },
        schedule = { ms, action ->
            val job = scope.launch { delay(ms); action() }
            val cancel: () -> Unit = { job.cancel() }; cancel
        })
    fun speak(chunks: List<String> = listOf("synthetic", "second")) { queue.speak(chunks, outcomes::add); clock.advanceBy(0) }
    fun close() { queue.stop(); scope.cancel() }
}

private class Engine43 : TtsEngine {
    lateinit var listener: TtsEngineListener
    val ids = mutableListOf<String>()
    var stops = 0
    override fun japanese() = TtsAvailability.READY
    override fun preferOfflineVoice() = TtsVoice.VOICE_OFFLINE
    override fun configure(listener: TtsEngineListener): Boolean { this.listener = listener; return true }
    override fun silence(ms: Long) {}
    override fun speak(text: String, id: String): Boolean { ids.add(id); return true }
    override fun stop() { stops++ }
    override fun shutdown() {}
}

fun main() = runBlocking {
    val url = "https://example.invalid/only-link"
    val cases = listOf(
        "URL display" to (listOf(reply43(fields = ",\"display_text\":\"$url\"")) to url),
        "empty display keeps delta" to (listOf(reply43("delta.text_append", ",\"text\":\"delta body\""), reply43(fields = ",\"display_text\":\"\"")) to "delta body"),
        "empty display falls back to transcript" to (listOf(reply43(fields = ",\"display_text\":\"\",\"transcript\":\"$url\"")) to url),
        "payload text final" to (listOf(reply43(fields = ",\"text\":\"text-only final\"")) to "text-only final"),
        "payload text done" to (listOf(reply43("delta.message_done", ",\"text\":\"text-only done\"")) to "text-only done"),
        "recognized empty" to (listOf(reply43(fields = ",\"display_text\":\"\"")) to "")
    )
    for ((name, data) in cases) {
        for (preAck in listOf(false, true)) v43("reply reader $name preAck=$preAck") {
            val turn = MuseTurn("main"); val reader = ReplyReader(turn)
            if (!preAck) reader.acknowledge(ack43, 0)
            data.first.forEach { reader.take(it, 1) }
            if (preAck) reader.acknowledge(ack43, 2)
            check(turn.replyText() == data.second && turn.replies["r"]!!.done && turn.replies["r"]!!.extracted)
        }
        v43("probe classification $name") {
            val (snapshot, text) = probe43(data.first)
            check(snapshot.result == if (data.second.isEmpty()) PttResult.OK_EMPTY else PttResult.OK_REPLY)
            check(text == data.second)
        }
    }
    v43("unextracted final cannot settle as empty") {
        val (snapshot, text) = probe43(listOf(reply43(fields = ",\"transcript\":{}")))
        check(snapshot.result == PttResult.NO_REPLY_TIMEOUT && text.isEmpty())
    }
    v43("readiness and empty transcript precedence preserved") {
        val turn = MuseTurn("main"); turn.acknowledge(ack43, 0)
        turn.feed(reply43(fields = ",\"text\":\"draft\",\"display_text_ready\":false"), 1)
        check(!turn.replies["r"]!!.done)
        val empty = MuseTurn("main"); empty.acknowledge(ack43, 0)
        empty.feed(reply43(fields = ",\"transcript\":\"\",\"content\":\"wrong\""), 1)
        check(empty.replyText().isEmpty() && empty.replies["r"]!!.extracted)
    }
    v43("empty display structured matching transcript") {
        val (s, text) = probe43(listOf(reply43(fields = """, "display_text":"", "transcript":{"messages":[{"role":"assistant","id":"other","content":[{"type":"text","text":"wrong"}]},{"role":"assistant","id":"r","content":[{"type":"text","text":"right"}]}]}""")))
        check(s.result == PttResult.OK_REPLY && text == "right")
    }
    v43("correlation remains strict for foreign parent and chat") {
        for (event in listOf(reply43(fields = ",\"text\":\"wrong\"", parent = "other"), reply43(fields = ",\"text\":\"wrong\"", chat = "other"))) {
            val turn = MuseTurn("main"); val reader = ReplyReader(turn); reader.acknowledge(ack43, 0); reader.take(event, 1)
            check(turn.replies.isEmpty())
        }
    }
    v43("early interrupt late created cancelled once then new audio plays") {
        val gate = ReplyGate(); gate.event(v6speech("old")); gate.event(v6turn("old"))
        gate.localInterrupt(); check(gate.takeCancel() == null)
        gate.event(created43("old-response")); check(gate.takeCancel() == "old-response")
        gate.event(created43("old-response")); check(gate.takeCancel() == null)
        check(gate.audio(v6audio("old-response")) == ReplyGate.Verdict.DROP)
        gate.event(v6speech("new")); gate.event(v6turn("new")); gate.event(created43("new-response"))
        check(gate.takeCancel() == null && gate.audio(v6audio("new-response")) == ReplyGate.Verdict.PLAY)
    }
    v43("new created first old tagged created late cannot cancel new input") {
        val gate = ReplyGate(); gate.event(v6speech("old")); gate.event(v6turn("old")); gate.localInterrupt()
        gate.event(v6speech("new")); gate.event(v6turn("new")); gate.event(created43("new-response"))
        check(gate.takeCancel() == null)
        gate.event(created43("old-response", "old")); check(gate.takeCancel() == "old-response")
        check(gate.openResponse == "new-response" && gate.audio(v6audio("old-response")) == ReplyGate.Verdict.DROP)
        check(gate.audio(v6audio("new-response")) == ReplyGate.Verdict.PLAY)
    }
    v43("interrupt after created cancels exact response before audio") {
        val gate = ReplyGate(); gate.event(created43("known")); gate.localInterrupt()
        check(gate.takeCancel() == "known" && gate.takeCancel() == null)
        check(gate.audio(v6audio("known")) == ReplyGate.Verdict.DROP)
    }
    v43("completed tail interrupt does not reserve cancel for next response") {
        val gate = ReplyGate(); gate.event(created43("tail"))
        gate.event(v6event("response.done") { put("response", buildJsonObject { put("id", "tail") }) })
        gate.localInterrupt(); gate.event(v6speech("new")); gate.event(v6turn("new")); gate.event(created43("next"))
        check(gate.takeCancel() == null && gate.audio(v6audio("next")) == ReplyGate.Verdict.PLAY)
    }
    v43("unknown old response after new speech never borrows reserved cancel") {
        val gate = ReplyGate(); gate.localInterrupt(); gate.event(v6speech("new")); gate.event(v6turn("new"))
        gate.event(created43("untagged")); check(gate.takeCancel() == null)
        check(gate.audio(v6audio("untagged")) == ReplyGate.Verdict.PLAY)
    }
    v43("unrelated done cannot consume pending cancel or reopen a completed response") {
        val gate = ReplyGate(); gate.localInterrupt()
        gate.event(v6event("response.done") { put("response", buildJsonObject { put("id", "unrelated-old") }) })
        gate.event(created43("unrelated-old")); check(gate.takeCancel() == null && gate.openResponse == null)
        gate.event(created43("interrupted")); check(gate.takeCancel() == "interrupted")
    }
    v43("driver warns after unresolved interrupt despite server traffic") {
        var now = 0L; val engine = V6Engine()
        val driver = VoiceCallDriver(engine, {}, 180_000, { now }, { 0L })
        val protocol = VoiceProtocol("synthetic", { now }, driver)
        driver.initialize(protocol); driver.onEvent(v6event("hatch.voice.session")); driver.prepared(protocol)
        driver.interrupt(); now = VoiceCallDriver.STALL_MS
        driver.onEvent(created43("stale"))
        check(driver.replyStalled())
        driver.onEvent(v6speech("new")); driver.onEvent(v6turn("new"))
        check(!driver.replyStalled()); driver.closeAudio()
    }
    for (newInputFirst in listOf(false, true)) v43("fake VM barge recovery newInputFirst=$newInputFirst") {
        val fixture = V6Fixture(this, scenario = {
            readyAudio(); send(v6speech("old")); send(v6turn("old", "old-message"))
            send(v6audio("old-audio")); awaitState { engine.inputs.size == 1 }
            call.interrupt()
            if (newInputFirst) {
                send(v6speech("new")); send(v6turn("new", "new-message")); send(created43("new-response", "new"))
            }
            send(created43("old-response", "old"))
            awaitState { received.any { it.string("type") == "response.cancel" } }
            check(received.filter { it.string("type") == "response.cancel" }.single().string("response_id") == "old-response")
            send(v6audio("old-response"))
            if (!newInputFirst) { send(v6speech("new")); send(v6turn("new", "new-message")); send(created43("new-response", "new")) }
            send(v6event("input_audio_buffer.speech_stopped")); send(v6audio("new-response"))
            awaitState { engine.inputs.size == 2 }
            check(engine.inputs.last().contentEquals(byteArrayOf(4, 1)))
            engine.capture(ByteArray(1920) { 7 }, false)
            awaitState { received.any { it.string("type") == "input_audio_buffer.append" } }
            call.stop()
        })
        check(fixture.result().endCall)
    }
    v43("BLE preceding packets and MTU23 final callback gate linger") {
        val drain = PairingNotificationDrain()
        drain.enqueue(listOf(ByteArray(20))) // preceding notification in flight
        check(drain.next() != null)
        drain.saved(0); drain.enqueue(List(4) { ByteArray(20) }) // synthetic fragmented auth_ok
        check(drain.decision(3_000) == PairingNotificationDrain.Decision.WAIT)
        repeat(4) { drain.sent(); check(drain.next() != null); check(drain.decision(4_000L + it) == PairingNotificationDrain.Decision.WAIT) }
        check(drain.next() == null && drain.decision(7_000) == PairingNotificationDrain.Decision.WAIT)
        drain.sent(); check(drain.decision(8_000) == PairingNotificationDrain.Decision.WAIT)
        check(drain.decision(10_999) == PairingNotificationDrain.Decision.WAIT)
        check(drain.decision(11_000) == PairingNotificationDrain.Decision.COMPLETE)
    }
    for (inFlight in listOf(false, true)) v43("BLE missing callback or subscription bounded inFlight=$inFlight") {
        val drain = PairingNotificationDrain(); drain.enqueue(listOf(ByteArray(20))); drain.saved(0)
        if (inFlight) drain.next()
        check(drain.decision(14_999) == PairingNotificationDrain.Decision.WAIT)
        check(drain.decision(15_000) == PairingNotificationDrain.Decision.TIMEOUT)
        drain.clear(); check(drain.next() == null && drain.decision(60_000) == PairingNotificationDrain.Decision.WAIT)
    }
    v43("BLE stop and failure erase transport queue without storage mutation") {
        val drain = PairingNotificationDrain(); drain.enqueue(listOf(ByteArray(20))); drain.saved(0); drain.next(); drain.clear()
        check(drain.next() == null && drain.decision(20_000) == PairingNotificationDrain.Decision.WAIT)
        val peripheral = File("src/gg/neighbor/musedive/pairing/BlePairingPeripheral.kt").readText()
        check("state.value = State.Completing(checked.vmName)" in peripheral && "auth_ok_notify_timeout" in peripheral)
        val completed = peripheral.substringAfter("PairingNotificationDrain.Decision.COMPLETE ->").substringBefore("PairingNotificationDrain.Decision.TIMEOUT")
        check("state.value = State.Paired(saved.vmName)" in completed)
        check("pairing.clear" !in peripheral)
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        check("State.Paired) { stopPairing(preserveState = true); restartLink() }" in service)
        check("state is BlePairingPeripheral.State.Completing" in service)
    }
    v43("TTS accepted without callbacks fails at start deadline") {
        val h = Tts43(); h.speak(); h.clock.advanceBy(4_999); check(h.queue.speaking.value)
        h.clock.advanceBy(1)
        check(!h.queue.speaking.value && h.queue.retainedChunks == 0 && h.outcomes == listOf(TtsOutcome.FAILED))
        check(h.queue.diagnostics.value.error == TtsError.TIMEOUT && h.flushes == 1); h.close()
    }
    v43("TTS onStart only expires at completion deadline") {
        val h = Tts43(); h.speak(); h.queue.started(h.ids.last()); h.clock.advanceBy(29_999)
        check(h.queue.speaking.value); h.clock.advanceBy(1)
        check(h.outcomes == listOf(TtsOutcome.FAILED)); h.close()
    }
    v43("TTS late callbacks and old timers cannot finish new session") {
        val h = Tts43(); h.speak(); val old = h.ids.last(); h.clock.advanceBy(5_000)
        h.speak(listOf("new")); val fresh = h.ids.last()
        h.queue.started(old); h.queue.done(old); h.queue.error(old, TtsError.ENGINE); h.queue.stopped(old)
        check(h.queue.speaking.value && h.outcomes.size == 1)
        h.queue.done(fresh); h.clock.advanceBy(60_000)
        check(h.outcomes == listOf(TtsOutcome.FAILED, TtsOutcome.COMPLETED)); h.close()
    }
    v43("TTS next chunk silence times out independently") {
        val h = Tts43(); h.speak(); h.queue.started(h.ids.last()); h.queue.done(h.ids.last()); h.clock.advanceBy(0)
        check(h.ids.size == 2 && h.queue.diagnostics.value.spokenChunks == 1)
        h.clock.advanceBy(5_000); check(h.outcomes == listOf(TtsOutcome.FAILED)); h.close()
    }
    v43("TTS stop and completion just before timeout finish exactly once") {
        for (stop in listOf(false, true)) {
            val h = Tts43(); h.speak(listOf("one")); h.clock.advanceBy(4_999)
            if (stop) h.queue.stop() else h.queue.done(h.ids.last())
            h.clock.advanceBy(60_000)
            check(h.outcomes == listOf(if (stop) TtsOutcome.STOPPED else TtsOutcome.COMPLETED)); h.close()
        }
    }
    v43("TTS length aware completion and duplicate starts are bounded") {
        val h = Tts43(); h.speak(listOf("字".repeat(2000))); val id = h.ids.last(); h.queue.started(id)
        h.clock.advanceBy(409_999); h.queue.started(id); check(h.queue.speaking.value)
        h.clock.advanceBy(1); check(h.outcomes == listOf(TtsOutcome.FAILED)); h.close()
    }
    v43("real engine deadline releases speech resources and permits next turn") {
        val clock = VoiceTestClock(); val scope = CoroutineScope(SupervisorJob() + clock)
        val engine = Engine43()
        val factory = object : TtsEngineFactory {
            override fun available() = true
            override fun create(initialized: (Boolean) -> Unit): TtsEngine { initialized(true); return engine }
        }
        val speaker = EngineTtsSpeaker(factory, { it() }, { clock.now }, deadlineScope = scope)
        var held = false; var releases = 0
        val resources = object : SpeechResources {
            override fun acquire(onLoss: () -> Unit): SpeechFocus { held = true; return SpeechFocus.GRANTED }
            override fun route() = SpeechRoute.BODY
            override fun release() { if (held) releases++; held = false }
        }
        val finished = mutableListOf<SpeechResult>()
        val speech = PttSpeechSession(scope, speaker, resources, { it() }, { true }, { _, _ -> }, { _, r -> finished.add(r) })
        speech.submit(1, listOf("synthetic")); clock.advanceBy(0); check(held && speaker.speaking.value)
        clock.advanceBy(5_000)
        check(!held && releases == 1 && !speech.active && !speaker.speaking.value && speech.retainedChunks == 0)
        check(finished.single().notice == SpeechNotice.FAILED && finished.single().diagnostics.error == TtsError.TIMEOUT)
        speech.submit(2, listOf("next")); clock.advanceBy(0); check(held && speaker.speaking.value)
        engine.listener.done(engine.ids.last()); clock.advanceBy(0)
        check(!held && releases == 2 && finished.last().outcome == TtsOutcome.COMPLETED)
        speech.shutdown(); scope.cancel()
    }
    v43("notification receiver private explicit all APIs and stale actions do not start service") {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(File("AndroidManifest.xml"))
        val node = doc.getElementsByTagName("receiver").item(0) as org.w3c.dom.Element
        val ns = "http://schemas.android.com/apk/res/android"
        check(doc.getElementsByTagName("receiver").length == 1 && node.getAttributeNS(ns, "exported") == "false")
        check(node.getElementsByTagName("intent-filter").length == 0)
        val source = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        val dispatch = source.substringAfter("fun notificationControl(action: String?)").substringBefore("fun pendingPttSpeakStop")
        check("instance?.takeUnless { it.destroyed || it.quitting } ?: return" in dispatch && "startForegroundService" !in dispatch)
        check("registerReceiver(controlReceiver" !in source)
        for (action in listOf("PTT_SPEAK_STOP", "VOICE_EXTEND")) check("Intent(context, NotificationControlReceiver::class.java).setAction($action)" in source)
    }
    println("v43: $passed43 checks passed")
}
