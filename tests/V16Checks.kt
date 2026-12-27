// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.tts.*
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.MuseJson
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import java.io.File

private var passed16 = 0
private inline fun v16(name: String, run: () -> Unit) { run(); passed16++; println("PASS v16 $name") }
private fun nonspace(s: String) = s.filterNot { it.isWhitespace() }
private class Speaker16(private val posts: ArrayDeque<() -> Unit>) : TtsSpeaker {
    var available = TtsAvailability.READY
    var prepareGate: CompletableDeferred<Unit>? = null
    var prepares = 0; var shutdowns = 0
    var now = 0L; var accept = true; var flushes = 0
    val enqueued = mutableListOf<Pair<String, String>>()
    val queue = TtsPlaybackQueue({ now }, { text, id -> enqueued.add(text to id); accept }, { flushes++ }, { posts.add(it) })
    override val speaking = queue.speaking
    override val diagnostics = queue.diagnostics
    override suspend fun prepare(): TtsAvailability {
        prepares++; prepareGate?.await()
        queue.configure(available, 25, TtsVoice.VOICE_OFFLINE)
        return available
    }
    override fun speak(chunks: List<String>, onDone: (TtsOutcome) -> Unit) = queue.speak(chunks, onDone)
    override fun stop() = queue.stop()
    override fun shutdown() { shutdowns++; stop() }
    fun done() = queue.done(enqueued.last().second)
    fun fail(error: TtsError = TtsError.SYNTHESIS) = queue.error(enqueued.last().second, error)
}
private class Resources16 : SpeechResources {
    var grant = true; var held = false; var acquires = 0; var releases = 0
    var loss: () -> Unit = {}
    override fun acquire(onLoss: () -> Unit): SpeechFocus {
        acquires++; loss = onLoss; held = grant
        return if (grant) SpeechFocus.GRANTED else SpeechFocus.FAILED
    }
    override fun route() = SpeechRoute.BLUETOOTH
    override fun release() { if (held) releases++; held = false }
}
private class Speech16 {
    var now = 0L
    val posts = ArrayDeque<() -> Unit>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val speaker = Speaker16(posts)
    val resources = Resources16()
    val state = PttRecordingSession { now }
    val finished = mutableListOf<SpeechResult>()
    val phases = mutableListOf<PttPhase>()
    var terminal: ((Long, SpeechResult) -> Unit)? = null
    val speech = PttSpeechSession(scope, speaker, resources, { posts.add(it) },
        state::acceptsSpeech,
        { id, d -> check(state.speaking(id, d)); phases.add(state.snapshot.phase) },
        { id, r -> if (terminal != null) terminal!!(id, r)
            else if (state.speechFinished(id, r)) { finished.add(r); phases.add(state.snapshot.phase) } })
    fun waiting(result: PttResult = PttResult.OK_REPLY): Long {
        val id = state.begin(false)!!
        state.captured(id, PttRecording(ByteArray(44), RecordingDiagnostics()))
        state.acknowledge(id)
        state.probe(id, PttProbeSnapshot(PttPhase.FINISHED, result = result), awaitSpeech = true)
        return id
    }
    fun drain() { var n = 0; while (posts.isNotEmpty()) { check(n++ < 1000); posts.removeFirst()() } }
    fun close() { speech.shutdown(); scope.cancel(); drain() }
}

private class Time16 : PttWait {
    var ms = 0L
    override suspend fun next(events: ReceiveChannel<PttSignal>, timeoutMs: Long): PttSignal? {
        repeat(8) { events.tryReceive().getOrNull()?.let { return it }; yield() }
        ms += timeoutMs
        return events.tryReceive().getOrNull()
    }
}
private class Transport16(val partial: Boolean, val stream: Boolean, val replyMode: PttResult? = null) : PttTransport {
    private var emit: (PttSignal) -> Unit = {}
    var closed = false
    override suspend fun subscribe(emit: (PttSignal) -> Unit) { this.emit = emit; emit(PttSignal.Opened(200)) }
    override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply {
        progress(1, 1, true)
        val name = if (partial) "delta.text_append" else "message.assistant"
        val field = if (partial) "text" else "display_text"
        if (replyMode !in listOf(PttResult.NO_REPLY_TIMEOUT, PttResult.CANCELLED)) {
            val body = if (replyMode == PttResult.OK_EMPTY) "" else "CANARY_PRIVATE_REPLY。"
            emit(PttSignal.Event(MuseJson.parse("""{"type":"event","event":"$name","payload":{"id":"CANARY_REPLY_ID","parent_message_id":"CANARY_PARENT_ID","$field":"$body"}}""".toByteArray()) as kotlinx.serialization.json.JsonObject))
            if (replyMode == PttResult.OK_EMPTY) emit(PttSignal.Event(MuseJson.parse("""{"type":"event","event":"task.status","payload":{"parent_message_id":"CANARY_PARENT_ID","status":"completed"}}""".toByteArray()) as kotlinx.serialization.json.JsonObject))
        }
        if (stream) emit(PttSignal.End)
        return HttpReply(200, """{"message_id":"CANARY_PARENT_ID"}""".toByteArray())
    }
    override fun alive() = true
    override suspend fun close() { closed = true }
}

private class Control16 {
    val h = Speech16()
    val slot = SpeechHandoff()
    val logs = mutableListOf<SpeechResult>()
    var cues = 0
    val control = PttSpeechControl(h.state, slot, h.speech, {}, logs::add, { cues++ })
    init { h.terminal = { id, result -> control.finished(id, result) } }
}
private class Engine16 : TtsEngine {
    var initialized: ((Boolean) -> Unit)? = null
    var listener: TtsEngineListener? = null
    var language = TtsAvailability.READY
    var voice = TtsVoice.VOICE_OFFLINE
    var voiceThrows = false
    var stops = 0; var closes = 0; var silences = 0
    var onClose: () -> Unit = {}
    val ids = mutableListOf<String>()
    override fun japanese() = language
    override fun preferOfflineVoice(): TtsVoice { if (voiceThrows) throw NullPointerException("synthetic"); return voice }
    override fun configure(listener: TtsEngineListener): Boolean { this.listener = listener; return true }
    override fun silence(ms: Long) { check(ms == 250L); silences++ }
    override fun speak(text: String, id: String): Boolean { ids.add(id); return true }
    override fun stop() { stops++ }
    override fun shutdown() { closes++; onClose() }
}
private class Factory16 : TtsEngineFactory {
    var present = true; var autoInit = true; var voiceThrows = false
    var language = TtsAvailability.READY
    var voice = TtsVoice.VOICE_OFFLINE
    val engines = mutableListOf<Engine16>()
    override fun available() = present
    override fun create(initialized: (Boolean) -> Unit): TtsEngine = Engine16().also {
        engines.add(it); it.initialized = initialized; it.voiceThrows = voiceThrows; it.language = language; it.voice = voice
        if (autoInit) initialized(true)
    }
}

fun main() = runBlocking {
    val formats = listOf(
        "# 見出し\n> 引用\n- 項目\n1. 手順" to "見出し\n引用\n項目\n手順",
        "**強調** *細字* __太字__ _斜体_" to "強調 細字 太字 斜体",
        "snake_case 2 * 3" to "snake_case 2 * 3",
        "[説明](https://invalid.example/a_(b))" to "説明",
        "![絵](https://invalid.example/x)後" to "後",
        "https://invalid.example/a https://invalid.example/b" to "リンク",
        "```kotlin\n# hidden\nsecret\n```\n本文" to "コード省略\n\n本文",
        "前\n~~~\n未閉じ # code" to "前\n\nコード省略",
        "```\nx\n```\n```\ny\n```" to "コード省略",
        "`inline_code`" to "inline_code",
        "|見出し|値|\n|---|:---:|\n|一|二|" to "見出し、値\n一、二",
        "---\n***\n___\n本文" to "本文",
        "\u0000本文\u0007\u007f" to "本文",
        "画像😀😀😀だけ✨✨" to "画像 だけ",
        "" to "", " \n\t" to "", "![絵](url)" to "", "😀✨!!!" to "",
    )
    formats.forEachIndexed { index, (raw, expected) -> v16("format pipeline case $index") {
        check(TtsText.format(raw) == expected) { "format case $index failed" }
    } }
    for ((index, input) in listOf("a。b！c？d!e?f.", "「はい。」次です。", "v0.16 is fine. next", "abc\ndef", "長文".repeat(2600), "a".repeat(1999) + "𠮷" + "b".repeat(2100), "あ、 ".repeat(2000)).withIndex()) {
        for (limit in listOf(2, 3, 17, 1999, 2000)) v16("split conservation case $index limit $limit") {
            val chunks = TtsText.split(input, limit)
            check(chunks.all { it.isNotBlank() && it.length <= limit && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
            check(nonspace(chunks.joinToString("")) == nonspace(input))
        }
    }
    for (length in listOf(1999, 2000, 2001, 4000, 4001)) v16("split exact boundary $length") {
        val chunks = TtsText.split("文".repeat(length))
        check(chunks.size == (length + 1999) / 2000 && chunks.sumOf { it.length } == length)
    }
    v16("closing punctuation stays with its sentence") {
        check(TtsText.split("「はい。」次。") == listOf("「はい。」", "次。"))
        check(TtsText.split("v0.16です。Version 1.2 done. next!") == listOf("v0.16です。", "Version 1.2 done.", "next!"))
    }
    v16("ASCII punctuation and newline boundaries") { check(TtsText.split("a!b?c. d\ne") == listOf("a!", "b?", "c.", "d", "e")) }
    v16("split rejects a surrogate-unsafe limit") { check(runCatching { TtsText.split("𠮷", 1) }.isFailure) }
    for (partial in listOf(false, true)) v16("partial suffix only after a nonempty list $partial") {
        check(TtsText.chunks("![image](url)", partial).isEmpty())
        val chunks = TtsText.chunks("本文。", partial)
        check(chunks == if (partial) listOf("本文。", "途中までです") else listOf("本文。"))
    }
    v16("malformed 64KiB markup bounded scan") {
        val raw = "[".repeat(32000) + "(".repeat(32000)
        check(TtsText.format(raw).length <= raw.length)
        check(TtsText.format("```\n" + raw) == "コード省略")
    }
    for (result in PttRecordingSession.SPEAKABLE) v16("state waiting speaking completed preserves classification $result") {
        val h = Speech16(); val id = h.waiting(result)
        h.speech.submit(id, TtsText.chunks("返信。", result != PttResult.OK_REPLY)); h.drain()
        check(h.state.snapshot.phase == PttPhase.SPEAKING && h.resources.held && h.speech.retainedChunks == 0)
        repeat(if (result == PttResult.OK_REPLY) 1 else 2) { h.speaker.done(); h.drain() }
        check(h.phases == listOf(PttPhase.SPEAKING, PttPhase.COMPLETED))
        check(h.state.snapshot.result == result && h.finished.single().outcome == TtsOutcome.COMPLETED && !h.finished.single().cue)
        check(!h.resources.held && h.resources.releases == 1 && h.speaker.queue.retainedChunks == 0)
        h.close()
    }
    for (availability in TtsAvailability.entries.filter { it != TtsAvailability.READY }) v16("unavailable fallback and retry $availability") {
        val h = Speech16(); val id = h.waiting(); h.speaker.available = availability
        h.speech.submit(id, listOf("返信。")); h.drain()
        check(h.phases == listOf(PttPhase.COMPLETED) && h.finished.single().notice == SpeechNotice.UNAVAILABLE && h.finished.single().cue)
        check(h.state.snapshot.speech.availability == availability && h.speech.retainedChunks == 0 && h.resources.acquires == 0)
        h.speaker.available = TtsAvailability.READY
        val next = h.waiting(); h.speech.submit(next, listOf("新しい返信。")); h.drain()
        check(h.speaker.prepares == 2 && h.state.snapshot.phase == PttPhase.SPEAKING)
        h.close()
    }
    v16("empty format completes without entering speaking") {
        val h = Speech16(); val id = h.waiting(); h.speech.submit(id, emptyList()); h.drain()
        check(h.phases == listOf(PttPhase.COMPLETED) && h.finished.single().cue && h.speaker.prepares == 0)
        h.close()
    }
    for (alreadySpoken in listOf(false, true)) v16("failure completes and cue depends on completed chunks $alreadySpoken") {
        val h = Speech16(); val id = h.waiting(PttResult.PARTIAL_STREAM)
        h.speech.submit(id, listOf("第一。", "第二。", "途中までです")); h.drain()
        if (alreadySpoken) { h.speaker.done(); h.drain() }
        h.speaker.fail(); h.drain()
        check(h.state.snapshot.phase == PttPhase.COMPLETED && h.state.snapshot.result == PttResult.PARTIAL_STREAM)
        check(h.finished.single().notice == SpeechNotice.FAILED && h.finished.single().cue == !alreadySpoken)
        check(h.speaker.queue.retainedChunks == 0 && !h.resources.held && h.speech.retainedChunks == 0)
        h.close()
    }
    v16("not installed speech error updates availability") {
        val h = Speech16(); val id = h.waiting(); h.speech.submit(id, listOf("返信")); h.drain()
        h.speaker.fail(TtsError.NOT_INSTALLED); h.drain()
        check(h.state.snapshot.speech.availability == TtsAvailability.MISSING_JAPANESE_DATA)
        h.close()
    }
    v16("focus denial never speaks or cues") {
        val h = Speech16(); val id = h.waiting(); h.resources.grant = false
        h.speech.submit(id, listOf("返信")); h.drain()
        check(h.speaker.enqueued.isEmpty() && !h.finished.single().cue && h.finished.single().diagnostics.focus == SpeechFocus.FAILED)
        check(!h.resources.held); h.close()
    }
    v16("focus loss stops immediately and completes on actor") {
        val h = Speech16(); val id = h.waiting(); h.speech.submit(id, listOf("第一", "第二")); h.drain()
        val late = h.speaker.enqueued.last().second
        h.resources.loss()
        check(!h.speaker.speaking.value && !h.resources.held && h.speaker.queue.retainedChunks == 0)
        h.drain(); h.speaker.queue.done(late); h.drain()
        check(h.finished.size == 1 && h.finished.single().diagnostics.focus == SpeechFocus.LOST && h.state.snapshot.phase == PttPhase.COMPLETED)
        h.close()
    }
    for (exit in listOf("voice", "quit", "forget", "mode", "record")) for (duringPrepare in listOf(false, true)) v16("priority teardown fences stale reply and callbacks $exit preparing $duringPrepare") {
        val h = Speech16(); val id = h.waiting()
        if (duringPrepare) h.speaker.prepareGate = CompletableDeferred()
        h.speech.submit(id, listOf("CANARY_SPEECH_BODY", "CANARY_SECOND_BODY")); h.drain()
        val old = h.speaker.enqueued.lastOrNull()?.second
        h.speech.stop(); h.state.discard(); h.speaker.prepareGate?.complete(Unit)
        val next = if (exit == "record") h.state.begin(false) else null
        if (old != null) { h.speaker.queue.done(old); h.speaker.queue.error(old, TtsError.NETWORK) }
        h.drain()
        check(h.state.snapshot.phase == if (next != null) PttPhase.PREPARING_BT else PttPhase.IDLE)
        check(h.finished.isEmpty() && h.speech.retainedChunks == 0 && h.speaker.queue.retainedChunks == 0 && !h.resources.held)
        check(!h.state.speaking(id, TtsDiagnostics()) && !h.state.acceptsSpeech(id))
        h.close()
    }
    v16("late old focus listener cannot stop replacement speech") {
        val h = Speech16(); val id = h.waiting(); h.speech.submit(id, listOf("旧")); h.drain()
        val oldLoss = h.resources.loss
        h.speech.stop(); h.state.discard()
        val next = h.waiting(); h.speech.submit(next, listOf("新")); h.drain()
        oldLoss(); h.drain()
        check(h.state.snapshot.phase == PttPhase.SPEAKING && h.speaker.speaking.value && h.resources.held)
        h.close()
    }
    for (terminal in listOf("done-stop", "error-stop", "stop-done", "shutdown-done", "replace-done")) v16("queue exactly once and stale utterance ignored $terminal") {
        val posts = ArrayDeque<() -> Unit>(); val s = Speaker16(posts); val outcomes = mutableListOf<TtsOutcome>()
        s.speak(listOf("一", "二"), outcomes::add); val old = s.enqueued.last().second
        when (terminal) {
            "done-stop" -> { s.done(); s.done(); s.stop() }
            "error-stop" -> { s.fail(); s.stop() }
            "stop-done" -> { s.stop(); s.queue.done(old) }
            "shutdown-done" -> { s.shutdown(); s.queue.done(old) }
            else -> {
                s.speak(listOf("三"), outcomes::add)
                s.queue.done(old); s.queue.error(old, TtsError.OUTPUT)
                check(s.speaking.value); s.done()
            }
        }
        while (posts.isNotEmpty()) posts.removeFirst()()
        check(outcomes.size == if (terminal == "replace-done") 2 else 1)
        check(s.queue.retainedChunks == 0 && !s.speaking.value)
        check(s.enqueued.all { it.second.matches(Regex("u[0-9]+")) })
    }
    v16("queue rejection flushes remaining text") {
        val posts = ArrayDeque<() -> Unit>(); val s = Speaker16(posts); s.accept = false; var done = 0
        s.speak(listOf("一", "二")) { check(it == TtsOutcome.FAILED); done++ }
        while (posts.isNotEmpty()) posts.removeFirst()()
        check(done == 1 && s.flushes == 1 && s.queue.retainedChunks == 0)
    }
    v16("queue TTFA and progress include numeric metrics only") {
        val posts = ArrayDeque<() -> Unit>(); val s = Speaker16(posts)
        s.speak(listOf("CANARY_TEXT", "SECOND")) { }
        s.now = 43; s.queue.started(s.enqueued.last().second); s.done()
        check(s.diagnostics.value.ttfaMs == 43L && s.diagnostics.value.spokenChunks == 1 && s.diagnostics.value.totalChunks == 2)
        check("CANARY" !in s.diagnostics.value.toString()); s.stop()
    }
    v16("handoff take and discard erase the only queued text holder") {
        val slot = SpeechHandoff(); check(slot.offer(1, listOf("CANARY_BODY")) { true })
        check(slot.retainedChunks == 1 && slot.take(2) == null)
        val taken = slot.take(1)!!; check(taken.size == 1 && slot.retainedChunks == 0); taken.clear()
        check(!slot.offer(2, listOf("CANARY_BODY")) { false })
        slot.offer(3, listOf("CANARY_BODY")) { true }; slot.clear()
        check(slot.take(3) == null && slot.retainedChunks == 0 && "CANARY" !in slot.toString())
    }
    for (compact in listOf(false, true)) v16("speaking UI stops on main and cover and locks settings $compact") {
        val ui = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT,
            compact = compact, pttProbe = PttProbeSnapshot(PttPhase.SPEAKING)))
        check(ui.capsuleText == "読み上げ中" && ui.orbLabel == "読み上げを止める" && ui.orbEnabled)
        check(ui.pttPrimaryAction == PttPrimaryAction.SPEAK_STOP && !ui.modeSwitchEnabled && !ui.autoSwitchEnabled && !ui.settingsEnabled)
        check(!ui.showPttDiscard && ui.endEnabled)
    }
    for (notice in listOf(SpeechNotice.UNAVAILABLE, SpeechNotice.FAILED)) v16("fallback completion visible without cues $notice") {
        val ui = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT,
            pttProbe = PttProbeSnapshot(PttPhase.COMPLETED, result = PttResult.OK_REPLY, speechNotice = notice)))
        check("完了" in ui.capsuleText && ui.orbEnabled)
    }
    for (phase in PttPhase.entries) v16("FGS media continuity by phase $phase") {
        val media = phase in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING, PttPhase.SUBSCRIBING,
            PttPhase.SENDING, PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING)
        check(pttForegroundMedia(phase) == media)
    }
    val allowed = AutoLinkConditions(paired = true, notifications = true)
    val skips = listOf(
        allowed.copy(paired = false) to AutoLinkResult.SKIP_UNPAIRED,
        allowed.copy(notifications = false) to AutoLinkResult.SKIP_NO_PERM,
        allowed.copy(autoCall = true) to AutoLinkResult.SKIP_AUTO_CALL,
        allowed.copy(cleanup = true) to AutoLinkResult.SKIP_CLEANUP,
        allowed.copy(recreated = true) to AutoLinkResult.SKIP_RECREATE,
        allowed.copy(finishing = true) to AutoLinkResult.SKIP_FINISHING,
        allowed.copy(allowedEntry = false) to AutoLinkResult.SKIP_ENTRY,
    )
    for ((conditions, expected) in skips) v16("automatic link suppresses $expected") {
        var starts = 0
        check(connectNormalLink(conditions) { starts++; true } == expected && starts == 0)
    }
    v16("automatic link success and blocked FGS are categories") {
        check(connectNormalLink(allowed) { true } == AutoLinkResult.STARTED)
        check(connectNormalLink(allowed) { false } == AutoLinkResult.FGS_BLOCKED)
        check(connectNormalLink(allowed) { throw SecurityException("CANARY_SECRET") } == AutoLinkResult.FGS_BLOCKED)
    }
    for (kind in listOf("grace", "pending", "cleanup", "recreate")) v16("auto-call decisions remain unchanged by normal link $kind") {
        val a = AutoCallController()
        val c = AutoCallController.Conditions(true, true, true, kind == "pending" || kind == "cleanup",
            if (kind == "cleanup") VoicePhase.ENDING else VoicePhase.IDLE, false)
        a.launch(kind != "recreate", false, false, c, 0)
        val before = listOf(a.consumed, a.autoOrigin, a.gracePending, a.pending, a.lastReason, a.previousPhase)
        var start = 0
        val result = connectNormalLink(allowed.copy(autoCall = a.gracePending || a.pending,
            cleanup = kind == "cleanup", recreated = kind == "recreate")) { start++; true }
        check(start == 0 && result != AutoLinkResult.STARTED)
        check(before == listOf(a.consumed, a.autoOrigin, a.gracePending, a.pending, a.lastReason, a.previousPhase))
    }
    for ((partial, stream) in listOf(false to false, true to false, true to true)) {
        val t = Time16(); val transport = Transport16(partial, stream); val views = mutableListOf<String>(); val logs = mutableListOf<String>()
        var handoffs = 0; var reply = ""; var category: PttResult? = null
        val probe = PttProbe(transport, "CANARY_DEVICE_ID", { t.ms }, t, { views.add(it.toString()) }, logs::add,
            { result, text -> category = result; reply = text; handoffs++ })
        val out = probe.run(PttProtocol.fixedWav())
        v16("real probe terminal-only private handoff partial $partial stream $stream") {
            check(handoffs == 1 && reply == "CANARY_PRIVATE_REPLY。" && transport.closed)
            check(category == if (!partial) PttResult.OK_REPLY else if (stream) PttResult.PARTIAL_STREAM else PttResult.PARTIAL_TIMEOUT)
            check(out.result == category && out.diagnostics.replyChars > 0)
            check((views + logs + out.toString()).none { "CANARY" in it || "activity_text" in it })
            reply = ""
        }
    }
    v16("raw reader text and correlation references explicitly discarded") {
        val reader = ReplyReader(MuseTurn())
        reader.acknowledge(MuseJson.parse("""{"message_id":"CANARY_ID"}""".toByteArray()) as kotlinx.serialization.json.JsonObject, 0)
        reader.take(MuseJson.parse("""{"type":"event","event":"message.assistant","payload":{"id":"CANARY_REPLY_ID","parent_message_id":"CANARY_ID","display_text":"CANARY_TEXT"}}""".toByteArray()) as kotlinx.serialization.json.JsonObject, 1)
        check(reader.turn.replyText() == "CANARY_TEXT")
        reader.clearSensitive(); check(reader.turn.replyText().isEmpty() && reader.turn.replies.isEmpty() && reader.turn.sessionId == null)
    }
    // Android boundary wiring: these checks complement executable queue/session/probe cases above.
    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val system = File("src/gg/neighbor/musedive/link/SystemTtsSpeaker.kt").readText()
    val resources = File("src/gg/neighbor/musedive/link/AndroidSpeechResources.kt").readText()
    v16("rejected reserved capture drops unused media foreground") {
        val cleanup = service.substringAfter("private fun releaseUnusedPttForeground(").substringBefore("private fun releaseStartReservation(")
        check("foreground.releasePtt(pttSession.snapshot.phase, capturing = false)" in cleanup)
        check("PTT_PROBE, PTT_RETRY" in cleanup)
        val seen = mutableListOf<ForegroundTypes>(); val fg = ForegroundState { seen.add(it); true }
        fg.capture(true); fg.releasePtt(PttPhase.COMPLETED, false)
        check(!fg.types.microphone && !fg.types.media && !seen.last().playback)
        fg.releasePtt(PttPhase.WAITING_REPLY, false); check(fg.types.media)
        fg.releasePtt(PttPhase.SPEAKING, false); check(fg.types.media)
    }
    v16("START branch independent of entry diagnostics and cleanup") {
        val branch = service.substringAfter("START -> {").substringBefore("else -> Unit")
        check("linkJob?.isActive" in branch && "restartLink()" in branch)
        check("autoGrace.value =" !in branch && "voiceAudioClosed.value =" !in branch && "Auto: launch" !in branch)
        val onCreate = activity.substringAfter("override fun onCreate(").substringBefore("private fun label")
        check(onCreate.indexOf("considerAuto(") < onCreate.indexOf("autoConnectNormal("))
        check("savedInstanceState != null" in onCreate && "auto.gracePending || auto.pending" in activity && "isFinishing" in activity)
    }
    v16("notification stop cannot recreate Service or reconnect") {
        val stop = service.substringAfter("private fun stopSpeechControl()").substringBefore("private fun interruptSpeech")
        check("phase != PttPhase.SPEAKING) return" in stop && "promote" !in stop && "restartLink" !in stop)
        check("PendingIntent.getBroadcast(context, 4," in service && "NotificationControlReceiver::class.java" in service && "instance?.stopSpeechControl(); return true" in service)
        val dispatcher = service.substringAfter("val action = intent?.action ?: START").substringBefore("val pttId")
        check(dispatcher.indexOf("action == PTT_SPEAK_STOP") < dispatcher.indexOf("interruptSpeech()"))
    }
    v16("voice priority stops speech after admission and promotion") {
        val entry = service.substringAfter("override fun onStartCommand(").substringBefore("app.status.running.value = true")
        val voice = entry.substringAfter("if (action == VOICE_TEST) {")
        check(voice.indexOf("startReservation.reserve") < voice.indexOf("interruptSpeech()"))
        check(voice.indexOf("foreground.voice(true)") < voice.indexOf("interruptSpeech()"))
        check("(!probeActive || speechControl.pending)" in voice)
        check("if (action in setOf(QUIT, FORGET, PTT_DISCARD)) { interruptSpeech(); pttReplyNotice = null }" in entry)
    }
    v16("offline voice preference bounded init and speech-only attributes") {
        check("queryIntentServices" in system && "private val timeoutMs: Long = 5_000" in File("src/gg/neighbor/musedive/core/tts/EngineTtsSpeaker.kt").readText() && "Locale.JAPANESE" in system)
        check("!it.isNetworkConnectionRequired" in system && "KEY_FEATURE_NOT_INSTALLED" in system)
        check("ERROR_NOT_INSTALLED_YET -> TtsError.NOT_INSTALLED" in system)
        check("AudioAttributes.USAGE_MEDIA" in system && "CONTENT_TYPE_SPEECH" in system && "leadingSilenceMs: Long = 0" in system)
        check("requestAudioFocus" !in system && "newWakeLock" !in system && "setCommunicationDevice" !in system)
    }
    v16("independent bounded wake and natural route observation") {
        check("PARTIAL_WAKE_LOCK" in resources && "acquire(600_000)" in resources && "getAudioDevicesForAttributes" in resources)
        val implementation = resources.substringAfter("class AndroidSpeechResources")
        check("startBluetoothSco" !in implementation && "setCommunicationDevice" !in implementation && "CallAudio." !in implementation)
        check("AudioManager.AUDIOFOCUS_LOSS_TRANSIENT" in resources && "SpeechFocus.FAILED" in resources)
        check("speech.shutdown()" in service && "registerReceiver(controlReceiver" !in service)
    }
    v16("auto link permission boundary and explicit permission path remain") {
        check("Build.VERSION.SDK_INT >= 33" in activity && "notificationPermissions().all(::granted)" in activity)
        check("private fun beginLink(selected: String)" in activity && "requestPermissions(missing.toTypedArray(), 202)" in activity)
        check("PttPrimaryAction.SPEAK_STOP -> action(MuseLinkService.PTT_SPEAK_STOP)" in activity)
        check("install.resolveActivity(packageManager) != null" in activity && "catch (_: RuntimeException)" in activity)
        check("State.Paired) { stopPairing(preserveState = true); restartLink() }" in service)
    }
    // agy implementation review regressions: execute the same core used at Android boundaries.
    val reviewStart = passed16
    val reviewFormats = listOf(
        "これは**重要**です" to "これは重要です",
        "明日までに*確認*して" to "明日までに確認して",
        "**先頭**と末尾の**強調**" to "先頭と末尾の強調",
        "foo_bar と __init__ と 2 * 3" to "foo_bar と __init__ と 2 * 3",
        "snake__case と __init__" to "snake__case と __init__",
        "これは__重要__です" to "これは重要です",
        "```code```\n次の文章。" to "code\n次の文章。",
        "> > 引用" to "引用",
        "今日は25℃と77℉、角度は90°、質量は1㎏です" to "今日は25℃と77℉、角度は90°、質量は1㎏です",
    )
    reviewFormats.forEachIndexed { i, (raw, expected) -> v16("F1 F9 formatting regression $i") {
        check(TtsText.format(raw) == expected) { "review format case $i" }
    } }
    v16("F9 malformed multiline destination preserves later paragraphs") {
        for (raw in listOf("[説明](https://invalid.example/a\n\n次の段落の本文 (注釈)",
            "[説明](https://invalid.example/a\n\n次の段落の本文)",
            "![絵](https://invalid.example/a\n\n次の段落)")) {
            val result = TtsText.format(raw)
            check("次の段落" in result)
        }
    }
    v16("F9 consecutive punctuation stays with sentence and conserves characters") {
        val input = "えっ？！すごい！！「はい。」次。"
        val chunks = TtsText.split(input)
        check(chunks == listOf("えっ？！", "すごい！！", "「はい。」", "次。"))
        check(chunks.all { it.any(Char::isLetterOrDigit) } && chunks.joinToString("") == input)
        for (limit in listOf(2, 3, 7)) check(nonspace(TtsText.split(input, limit).joinToString("")) == nonspace(input))
    }
    for (alive in listOf(false, true)) for (permission in listOf(false, true)) v16("F2 mode discard never starts service alive $alive permission $permission") {
        var controls = 0; var starts = 0
        check(dispatchServiceControl(true, alive, { controls++ }, { starts++; permission }))
        check(starts == 0 && controls == if (alive) 1 else 0)
    }
    v16("F2 normal explicit start still dispatches") {
        var starts = 0
        check(dispatchServiceControl(false, false, { error("local") }, { starts++; true }) && starts == 1)
    }
    for (kind in listOf("voice", "record")) for (pending in listOf(false, true)) v16("F3 rejected admission preserves speech $kind pending $pending") {
        val c = Control16(); val id = c.h.waiting()
        if (pending) c.control.offer(id, listOf("synthetic")) { true }
        else { c.h.speech.submit(id, listOf("synthetic")); c.h.drain() }
        val before = c.h.state.snapshot
        val reservation = PttStartReservation()
        val admitted = reservation.reserve(if (kind == "voice") PttStartReservation.Owner.VOICE else PttStartReservation.Owner.PTT) { false }
        check(!c.control.interrupt(admitted) && c.control.pending)
        check(c.h.state.snapshot == before && c.logs.isEmpty())
        if (pending) check(c.slot.retainedChunks == 1) else check(c.h.speaker.speaking.value)
        c.h.close()
    }
    for (window in listOf("handoff", "prepare", "speaking", "snapshot")) v16("F3 F5 admitted voice fences every reply window $window") {
        val c = Control16(); val id = c.h.waiting()
        when (window) {
            "handoff" -> c.control.offer(id, listOf("synthetic")) { true }
            "prepare" -> { c.h.speaker.prepareGate = CompletableDeferred(); c.h.speech.submit(id, listOf("synthetic")); c.h.drain() }
            "speaking" -> { c.h.speech.submit(id, listOf("synthetic")); c.h.drain() }
        }
        check(c.control.pending && c.control.interrupt())
        c.h.speaker.prepareGate?.complete(Unit)
        c.control.snapshot(id, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.OK_REPLY))
        check(!c.control.offer(id, listOf("late synthetic")) { true })
        c.control.consume(id); c.h.drain()
        check(c.h.state.snapshot.phase == PttPhase.COMPLETED && c.slot.retainedChunks == 0)
        check(!c.h.speaker.speaking.value && !c.h.resources.held && c.logs.size == 1)
        check(c.logs.single().outcome == TtsOutcome.STOPPED && !c.control.interrupt())
        c.h.close()
    }
    v16("F3 handoff before queued terminal snapshot is fenced") {
        val c = Control16(); val id = c.h.state.begin(false)!!
        c.h.state.captured(id, PttRecording(ByteArray(44), RecordingDiagnostics())); c.h.state.acknowledge(id)
        check(c.control.offer(id, listOf("synthetic")) { true } && c.control.pending)
        check(c.control.interrupt())
        c.control.snapshot(id, PttProbeSnapshot(PttPhase.FINISHED, result = PttResult.OK_REPLY))
        c.control.consume(id); c.h.drain()
        check(c.h.state.snapshot.phase == PttPhase.IDLE && c.logs.size == 1 && c.slot.retainedChunks == 0)
        c.h.close()
    }
    for (path in listOf("button", "notification", "voice")) v16("F5 stop diagnostics exactly once retains numeric progress $path") {
        val c = Control16(); val id = c.h.waiting(PttResult.PARTIAL_STREAM)
        c.h.speech.submit(id, listOf("one", "two")); c.h.drain()
        c.h.speaker.now = 37; c.h.speaker.queue.started(c.h.speaker.enqueued.last().second)
        c.h.speaker.done(); c.h.drain()
        check(c.control.interrupt()); c.h.drain()
        val result = c.logs.single()
        check(result.diagnostics.spokenChunks == 1 && result.diagnostics.totalChunks == 2 && result.diagnostics.ttfaMs == 37L)
        check(result.diagnostics.route == SpeechRoute.BLUETOOTH && c.h.state.snapshot.result == PttResult.PARTIAL_STREAM)
        check(!c.control.finished(id, result) && c.logs.size == 1)
        c.h.close()
    }
    for (stopFirst in listOf(false, true)) v16("F5 completion and manual stop publish one terminal result stop first $stopFirst") {
        val c = Control16(); val id = c.h.waiting()
        c.h.speech.submit(id, listOf("synthetic")); c.h.drain()
        val utterance = c.h.speaker.enqueued.single().second
        if (stopFirst) c.control.interrupt()
        c.h.speaker.queue.done(utterance); c.h.drain()
        check(!c.control.interrupt())
        check(c.logs.single().outcome == if (stopFirst) TtsOutcome.STOPPED else TtsOutcome.COMPLETED)
        check(c.h.state.snapshot.phase == PttPhase.COMPLETED && !c.h.resources.held)
        c.h.close()
    }
    v16("F3 foreground microphone cannot be lost to concurrent completion") {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val seen = java.util.Collections.synchronizedList(mutableListOf<ForegroundTypes>())
        val fg = ForegroundState {
            if (it.voice && seen.isEmpty()) { entered.countDown(); check(release.await(2, java.util.concurrent.TimeUnit.SECONDS)) }
            seen.add(it); true
        }
        val failed = java.util.concurrent.atomic.AtomicBoolean()
        val voice = Thread { try { check(fg.voice(true)) } catch (_: Throwable) { failed.set(true) } }
        voice.start(); check(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        val complete = Thread { try { fg.media(false) } catch (_: Throwable) { failed.set(true) } }
        complete.start(); release.countDown(); voice.join(2000); complete.join(2000)
        check(!voice.isAlive && !complete.isAlive && !failed.get())
        check(seen.size == 2 && seen.all { it.audio && it.playback } && fg.types.voice)
    }
    for (phase in listOf(PttPhase.RETRY_PENDING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING)) v16("F7 retry promotion rollback and queued failure release $phase") {
        var allowedPromotion = true
        val fg = ForegroundState { allowedPromotion }
        fg.releasePtt(phase, false); val before = fg.types
        allowedPromotion = false
        check(!fg.media(true) && fg.types == before)
        allowedPromotion = true
        check(fg.media(true)); check(fg.releasePtt(phase, false))
        check(!fg.types.microphone && fg.types.media == pttForegroundMedia(phase))
    }
    for (alive in listOf(false, true)) for (pending in listOf(false, true)) v16("F6 settings refresh lifetime guard alive $alive pending $pending") {
        val s = Speaker16(ArrayDeque()); s.available = TtsAvailability.MISSING_JAPANESE_DATA
        s.queue.configure(TtsAvailability.MISSING_JAPANESE_DATA, 0)
        val refreshed = refreshTtsAvailability(alive, pending, s)
        check(refreshed == (alive && !pending) && s.prepares == if (refreshed) 1 else 0)
    }
    v16("F6 settings return re-evaluates installed Japanese data and leaves READY cached") {
        val s = Speaker16(ArrayDeque()); s.queue.configure(TtsAvailability.MISSING_JAPANESE_DATA, 0)
        check(refreshTtsAvailability(true, false, s) && s.diagnostics.value.availability == TtsAvailability.READY)
        check(!refreshTtsAvailability(true, false, s) && s.prepares == 1)
    }
    v16("F2 F6 F7 Android controls preserve lifetime and refresh wiring") {
        val open = activity.substringAfter("private fun openSettings()").substringBefore("private fun buildSettings()")
        check("beginLink(" !in open && "requestPermissions(" !in open)
        check("autoConnectNormal()" in open && "MuseLinkService.refreshTtsAvailability()" in open)
        val resume = activity.substringAfter("override fun onResume()").substringBefore("override fun onPause()")
        check("if (screen == Screen.SETTINGS) MuseLinkService.refreshTtsAvailability()" in resume)
        val start = service.substringAfter("fun start(context: Context").substringBefore("fun pendingPttSpeakStop")
        check("dispatchServiceControl(action == PTT_DISCARD" in start && "discardPttControl(pttSessionId)" in start)
        val retry = service.substringAfter("} else if (action == PTT_RETRY) {").substringBefore("} else if (!foreground.refresh())")
        check("foreground.media(true)" in retry && "startReservation.release(PttStartReservation.Owner.PTT)" in retry)
        check("if (!app.status.running.value) stopSelf()" in retry)
    }
    v16("F6 real engine settings refresh recovers after Japanese data install") {
        val f = Factory16(); f.language = TtsAvailability.MISSING_JAPANESE_DATA
        val s = EngineTtsSpeaker(f, { it() }, { 0L })
        check(s.prepare() == TtsAvailability.MISSING_JAPANESE_DATA && f.engines.single().closes == 1)
        f.language = TtsAvailability.READY
        check(refreshTtsAvailability(true, false, s) && s.diagnostics.value.availability == TtsAvailability.READY)
        check(f.engines.size == 2 && !refreshTtsAvailability(true, false, s))
        s.shutdown()
    }
    for (voiceThrows in listOf(false, true)) v16("F8 OEM optional voice failure preserves Japanese default $voiceThrows") {
        val f = Factory16(); f.voiceThrows = voiceThrows
        val s = EngineTtsSpeaker(f, { it() }, { 0L })
        check(s.prepare() == TtsAvailability.READY)
        check(s.diagnostics.value.voice == if (voiceThrows) TtsVoice.UNKNOWN else TtsVoice.VOICE_OFFLINE)
        check(f.engines.single().closes == 0); s.shutdown()
    }
    v16("F8 network fallback remains diagnosed and visible in settings") {
        val f = Factory16(); f.voice = TtsVoice.NETWORK
        val s = EngineTtsSpeaker(f, { it() }, { 0L })
        check(s.prepare() == TtsAvailability.READY && s.diagnostics.value.voice == TtsVoice.NETWORK)
        check("ネットワーク音声" in activity && "外部の音声合成サービスへ送信" in activity)
        s.shutdown()
    }
    v16("F11 engine absence can recover on a later prepare") {
        val f = Factory16(); f.present = false
        val s = EngineTtsSpeaker(f, { it() }, { 0L })
        check(s.prepare() == TtsAvailability.NO_ENGINE && f.engines.isEmpty())
        f.present = true
        check(s.prepare() == TtsAvailability.READY && f.engines.size == 1)
        s.shutdown()
    }
    v16("F11 engine init timeout retries and rejects late OnInit") {
        val f = Factory16(); f.autoInit = false
        val s = EngineTtsSpeaker(f, { it() }, { 0L }, timeoutMs = 20)
        check(s.prepare() == TtsAvailability.INIT_FAILED && s.diagnostics.value.error == TtsError.TIMEOUT)
        val old = f.engines.single(); check(old.closes == 1)
        f.autoInit = true; check(s.prepare() == TtsAvailability.READY && f.engines.size == 2)
        old.initialized!!(true); check(s.diagnostics.value.availability == TtsAvailability.READY)
        s.shutdown(); check(f.engines.all { it.closes == 1 })
    }
    v16("F11 timed-out queued engine construction never runs after shutdown") {
        val pending = ArrayDeque<() -> Unit>(); val f = Factory16()
        val s = EngineTtsSpeaker(f, { pending.add(it) }, { 0L }, timeoutMs = 20)
        check(s.prepare() == TtsAvailability.INIT_FAILED); s.shutdown()
        while (pending.isNotEmpty()) pending.removeFirst()()
        check(f.engines.isEmpty() && s.prepare() == TtsAvailability.INIT_FAILED)
    }
    for (error in listOf(TtsError.SYNTHESIS, TtsError.NOT_INSTALLED, TtsError.NETWORK)) v16("F11 engine reinitializes after error $error") {
        val f = Factory16(); val s = EngineTtsSpeaker(f, { it() }, { 0L })
        check(s.prepare() == TtsAvailability.READY)
        var outcomes = 0; s.speak(listOf("synthetic")) { check(it == TtsOutcome.FAILED); outcomes++ }
        val old = f.engines.single(); old.listener!!.error(old.ids.last(), error)
        check(outcomes == 1 && !s.speaking.value)
        check(s.prepare() == TtsAvailability.READY && f.engines.size == 2 && old.closes == 1)
        old.listener!!.done(old.ids.last()); check(outcomes == 1)
        s.shutdown()
    }
    v16("F4 detached engine disposal permits cross-thread queue callback") {
        val f = Factory16(); val s = EngineTtsSpeaker(f, { it() }, { 0L })
        check(s.prepare() == TtsAvailability.READY)
        val old = f.engines.single(); var callbackReturned = false
        old.onClose = {
            val t = Thread { s.speak(listOf("synthetic")) {}; callbackReturned = true }
            t.isDaemon = true; t.start(); t.join(1000)
            check(!t.isAlive)
        }
        s.shutdown(); check(callbackReturned && old.closes == 1)
    }
    v16("F4 leading silence belongs to each first utterance after replacement") {
        val f = Factory16(); val s = EngineTtsSpeaker(f, { it() }, { 0L }, leadingSilenceMs = 250)
        check(s.prepare() == TtsAvailability.READY)
        val engine = f.engines.single()
        s.speak(listOf("first", "second")) {}; val old = engine.ids.last()
        engine.listener!!.done(old); check(engine.silences == 1)
        s.speak(listOf("replacement")) {}; check(engine.silences == 2)
        engine.listener!!.done(old); check(engine.silences == 2)
        engine.listener!!.done(engine.ids.last()); s.shutdown()
    }
    v16("F10 pairing suppresses launch and manual START defense") {
        var starts = 0
        check(connectNormalLink(allowed.copy(pairing = true)) { starts++; true } == AutoLinkResult.SKIP_PAIRING)
        check(starts == 0)
        val branch = service.substringAfter("START -> {").substringBefore("else -> Unit")
        check("peripheral == null && !app.status.pairingActive.value" in branch && "AutoLink:" !in branch)
    }
    v16("F10 connected auto link does not dispatch or duplicate startup") {
        var starts = 0
        check(connectNormalLink(allowed.copy(running = true)) { starts++; true } == AutoLinkResult.ALREADY_RUNNING && starts == 0)
        check("pairing = app.status.pairingActive.value" in activity)
    }
    for (phase in listOf(PttPhase.SPEAKING, PttPhase.COMPLETED, PttPhase.IDLE)) v16("F11 notification transition and public stop action $phase") {
        val n = NotificationUiState.link(PttProbeSnapshot(phase, result = PttResult.OK_REPLY), true, true, 0,
            VoiceSnapshot(phase = VoicePhase.LISTENING), true, "standby")
        when (phase) {
            PttPhase.SPEAKING -> check(n.actions == listOf(NotificationAction.PTT_SPEAK_STOP, NotificationAction.QUIT) && n.publicVisibility && !n.chronometer)
            PttPhase.COMPLETED -> check(n.actions == listOf(NotificationAction.QUIT) && n.publicVisibility && !n.chronometer)
            else -> check(n.actions == listOf(NotificationAction.MUTE, NotificationAction.STOP) && n.chronometer && n.publicVisibility)
        }
    }
    v16("F12 new speaking snapshot has fresh initial metrics") {
        val h = Speech16(); var id = h.waiting()
        h.speech.submit(id, listOf("old", "old")); h.drain()
        h.speaker.now = 99; h.speaker.queue.started(h.speaker.enqueued.last().second); h.speaker.done(); h.speaker.done(); h.drain()
        h.state.discard(); id = h.waiting()
        val seen = mutableListOf<TtsDiagnostics>(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val next = PttSpeechSession(scope, h.speaker, h.resources, { h.posts.add(it) }, h.state::acceptsSpeech,
            { _, d -> seen.add(d) }, { _, _ -> })
        next.submit(id, listOf("new")); h.drain()
        check(seen.single().ttfaMs == 0L && seen.single().spokenChunks == 0 && seen.single().totalChunks == 1)
        next.shutdown(); scope.cancel(); h.close()
    }

    for (result in listOf(PttResult.OK_REPLY, PttResult.PARTIAL_TIMEOUT, PttResult.PARTIAL_STREAM,
        PttResult.OK_EMPTY, PttResult.NO_REPLY_TIMEOUT, PttResult.CANCELLED)) v16("F11 real probe through handoff playback state and fallback $result") {
        val c = Control16(); val t = Time16()
        val transport = Transport16(result in listOf(PttResult.PARTIAL_TIMEOUT, PttResult.PARTIAL_STREAM), result == PttResult.PARTIAL_STREAM, result)
        val id = c.h.state.begin(false)!!; val wav = PttProtocol.fixedWav()
        c.h.state.captured(id, PttRecording(wav, RecordingDiagnostics()))
        val diagnostics = mutableListOf<String>(); var callbacks = 0
        lateinit var probe: PttProbe
        probe = PttProbe(transport, "CANARY_DEVICE_ID", { t.ms }, t,
            onSnapshot = { p -> c.h.posts.add { c.control.snapshot(id, p) }; diagnostics.add(p.toString()) },
            onEvent = diagnostics::add, onReply = { category, text ->
                callbacks++; c.h.drain(); check(category == result)
                check(c.control.offer(id, TtsText.chunks(text, category != PttResult.OK_REPLY)) { true })
                c.h.posts.add { c.control.consume(id) }
            })
        val out = probe.runWithWav({ c.h.state.wav(id)!! }, message = null, onAcknowledged = {
            c.h.posts.add { c.h.state.acknowledge(id) }
            if (result == PttResult.CANCELLED) probe.cancel()
        })
        c.h.drain()
        check(out.result == result && callbacks == 1 && transport.closed && wav.all { it == 0.toByte() })
        if (result in PttRecordingSession.SPEAKABLE) {
            check(c.h.state.snapshot.phase == PttPhase.SPEAKING && c.h.resources.held)
            repeat(if (result == PttResult.OK_REPLY) 1 else 2) { c.h.speaker.done(); c.h.drain() }
            check(c.logs.single().outcome == TtsOutcome.COMPLETED && c.cues == 0)
        } else check(c.h.speaker.enqueued.isEmpty() && !c.h.resources.held && c.cues == 1 && c.logs.isEmpty())
        check(c.h.state.snapshot.phase == PttPhase.COMPLETED && c.h.state.snapshot.result == result && c.slot.retainedChunks == 0)
        check((diagnostics + c.logs.map { it.toString() } + c.h.state.snapshot.toString()).none { "CANARY" in it })
        c.h.close()
    }
    for (action in listOf("voice", "quit")) for (window in listOf("snapshot", "handoff")) v16("F11 real probe reply race $action window $window") {
        val c = Control16(); val t = Time16(); val transport = Transport16(false, false)
        val id = c.h.state.begin(false)!!
        c.h.state.captured(id, PttRecording(PttProtocol.fixedWav(), RecordingDiagnostics()))
        fun interrupt() {
            check(c.control.pending); c.control.interrupt()
            if (action == "quit") c.h.state.discard()
        }
        val probe = PttProbe(transport, "CANARY_DEVICE_ID", { t.ms }, t,
            onSnapshot = { p -> c.h.posts.add { c.control.snapshot(id, p) } },
            onReply = { _, text ->
                c.h.drain()
                if (window == "snapshot") interrupt()
                val offered = c.control.offer(id, TtsText.chunks(text, false)) { true }
                check(offered == (window == "handoff"))
                if (window == "handoff") interrupt()
                c.h.posts.add { c.control.consume(id) }
            })
        probe.runWithWav({ c.h.state.wav(id)!! }, message = null, onAcknowledged = { c.h.posts.add { c.h.state.acknowledge(id) } })
        c.h.drain()
        check(c.h.state.snapshot.phase == if (action == "quit") PttPhase.IDLE else PttPhase.COMPLETED)
        check(c.h.speaker.enqueued.isEmpty() && c.slot.retainedChunks == 0 && c.logs.size == 1 && !c.h.resources.held)
        c.h.close()
    }

    val reviewCount = passed16 - reviewStart
    v16("all display surfaces and diagnostics exclude body and identifiers") {
        val h = Speech16(); val id = h.waiting(PttResult.PARTIAL_TIMEOUT)
        h.speech.submit(id, listOf("CANARY_PRIVATE_REPLY", "CANARY_ID")); h.drain()
        val strings = listOf(h.state.snapshot.toString(), h.speech.diagnostics().toString(), pttResultDiagnostic(h.state.snapshot, 0),
            UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = h.state.snapshot)).toString())
        check(strings.none { "CANARY" in it }); h.close()
    }
    check(passed16 - reviewCount == 135) { "Original v0.16 checks must all remain" }
    println("v0.16 breakdown: original ${passed16 - reviewCount}, implementation review $reviewCount")
    println("PASS: $passed16 v0.16 checks. Synthetic speech, lifecycle and link data only.")
}
