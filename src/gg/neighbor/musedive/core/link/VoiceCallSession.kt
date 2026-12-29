// Portions ported from Muse Gadget SDK voice_call.py, commit e924c05.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0; see NOTICE.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import java.util.Base64
import gg.neighbor.musedive.core.ui.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.*

/** Android implementation is replaceable by a synthetic engine in JVM integration tests.
 * start and close run on separate workers; implementations must tolerate close during start.
 * onPcm always contains one raw PCM16LE 24k mono frame, including during mute/gating. */
interface VoiceAudioEngine {
    fun start(onPcm: (ByteArray, Boolean) -> Unit, onFailure: () -> Unit)
    fun startCue()
    /** Blocking, bounded drain; called only on the background ending worker. */
    fun endCue()
    fun receive(pcm: ByteArray)
    fun flush()
    /** Reversible remote playback gain; must preserve queued audio and capture gating. */
    fun duckPlayback(value: Boolean)
    fun muted(value: Boolean)
    fun localGated(): Boolean
    fun rms(): Double
    fun playbackRms(): Double
    fun bluetoothRoute(): Boolean
    /** Remote speech only. Local cues never renew idle activity. */
    fun audible(): Boolean
    fun queuedMs(): Long
    fun diagnostics(): String
    fun close()
}

/** A one-shot real-audio call. All network cleanup remains in the admission owner's single finally. */
class VoiceCallSession(
    record: MusePairingRecord,
    http: MuseHttp,
    sockets: LinkSocketFactory,
    appVersion: String,
    engine: VoiceAudioEngine,
    onEvent: (String) -> Unit = {},
    onResult: (VoiceAdmissionProbe.Result) -> Unit = {},
    normalVm: String? = null,
    timings: VoiceAdmissionProbe.Timings = VoiceAdmissionProbe.Timings(bodyMs = 1_800_000),
    idleMs: Long = 180_000,
    monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    epochMs: () -> Long = System::currentTimeMillis,
    onSnapshot: (VoiceSnapshot) -> Unit = {},
) {
    private val driver = VoiceCallDriver(engine, onEvent, idleMs, monotonicMs, epochMs, timings.bodyMs, onSnapshot)
    private val probe = VoiceAdmissionProbe(record, http, sockets, appVersion, onEvent, onResult,
        normalVm = normalVm, timings = timings, monotonicMs = monotonicMs, epochMs = epochMs, audioDriver = driver)
    val audioClosed get() = driver.audioClosed
    val result get() = probe.result
    suspend fun run(): VoiceAdmissionProbe.Result = probe.run()
    fun stop() = probe.stop()
    fun close() { driver.stop(); driver.closeAudio(); probe.close() }
    fun setMuted(value: Boolean) = driver.setMuted(value)
    fun interrupt() = driver.interrupt()
    fun stats(): String = driver.stats()
    fun snapshot(): VoiceSnapshot = driver.snapshot()
    fun extendIdle(): Boolean = driver.extendIdle()
}

/** Small synchronized capture queue. No network operation holds this monitor. */
internal class VoiceUplink {
    data class Frame(val pcm: ByteArray, val epoch: Long, val silent: Boolean)
    private val frames = ArrayDeque<Frame>()
    private var retained = 0
    private var epoch = 0L
    var ready = false; private set
    var held = false; private set
    var muted = false; private set
    private var gated = false
    private var stopped = false
    var preReadyDrops = 0L; private set
    var holdDrops = 0L; private set
    var gateDrops = 0L; private set
    var staleDrops = 0L; private set
    var overflowDrops = 0L; private set
    var invalidFrames = 0L; private set
    private fun invalidate() { epoch++; staleDrops += frames.size; frames.clear(); retained = 0 }
    @Synchronized fun beginBarge() { invalidate() }
    @Synchronized fun silence() = Frame(ByteArray(1920), epoch, true)
    @Synchronized fun ready() { ready = true }
    @Synchronized fun hold(value: Boolean) { if (held != value) invalidate(); held = value }
    @Synchronized fun mute(value: Boolean) { if (muted != value) invalidate(); muted = value }
    @Synchronized fun gate(value: Boolean) { if (value && !gated && !muted) invalidate(); gated = value }
    @Synchronized fun stop() { stopped = true; invalidate() }
    @Synchronized fun capture(pcm: ByteArray, localGate: Boolean, retain: Boolean = false): Boolean {
        gate(localGate)
        if (pcm.size != 1920) { invalidFrames++; return false }
        if (!ready) { preReadyDrops++; return false }
        if (held || stopped) { holdDrops++; return false }
        if (!muted && gated) { gateDrops++; return false }
        // A confirmed prefix (at most 32 frames) must survive the quiet handoff.
        // Continuing capture keeps its own existing newest-32 bound.
        if (frames.size - retained == 32) { frames.removeAt(retained); overflowDrops++ }
        frames.addLast(Frame(if (muted) ByteArray(1920) else pcm.copyOf(), epoch, muted))
        if (retain) retained++
        return true
    }
    @Synchronized fun poll(): Frame? = if (frames.isEmpty()) null else {
        if (retained > 0) retained--
        frames.removeFirst()
    }
    @Synchronized fun current(frame: Frame, localGate: Boolean): Boolean {
        gate(localGate)
        return ready && !held && !stopped && (muted || !gated) && frame.epoch == epoch
    }
    @Synchronized fun count() = frames.size
    @Synchronized fun metrics() = "preReadyDrop=$preReadyDrops holdDrop=$holdDrops gateDrop=$gateDrops staleDrop=$staleDrops overflowDrop=$overflowDrops invalidFrame=$invalidFrames"
}

/** Public only so the shared admission constructor can accept its optional real-audio driver. */
class VoiceCallDriver internal constructor(
    private val engine: VoiceAudioEngine,
    private val event: (String) -> Unit,
    private val idleMs: Long,
    private val clock: () -> Long,
    private val epochMs: () -> Long,
    private val overallLimitMs: Long = 1_800_000,
    private val onSnapshot: (VoiceSnapshot) -> Unit = {},
) {
    internal val uplink = VoiceUplink()
    private val gate = ReplyGate()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val initReady = CompletableDeferred<Unit>()
    private val remoteSignal = CompletableDeferred<Unit>()
    private val closing = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    private val ending = AtomicBoolean(false)
    private val endComplete = CompletableDeferred<Unit>()
    @Volatile private var audioReady = false
    private var speaking = false
    @Volatile var audioClosed = false; private set
    @Volatile private var stopRequested = false
    @Volatile private var remoteEnded = false
    @Volatile private var audioFailed = false
    @Volatile private var activity = clock()
    @Volatile private var readyAt = 0L
    private val started = clock()
    private var sent = 0L
    private var silenceSent = 0L
    private var contentSent = 0L
    private var received = 0L
    private var receivedBytes = 0L
    private var fencedDrops = 0L
    private var wordsCount = 0L
    private var preparationIdle = false
    private var receivedAudio = false
    private var heldBytes = 0
    private val heldPcm = mutableListOf<ByteArray>()
    private val activeTurns = linkedMapOf<String, String>()
    private val settledTurns = linkedMapOf<String, String>()
    private val cancels = Channel<String>(ReplyGate.MAX_IDS)
    private var queuedCancels = 0L
    private var sentCancels = 0L
    private var awaitingBargeCancel = false
    private var bargeBoundary = 0L
    private var bargeHandoff = false
    private var bargeQuietLeft = 0
    private var bargeQuietSent = 0L
    private var inputSuppressed = 0L
    private var interruptedAt: Long? = null
    private val idleDetector = IdleActivityDetector()
    private enum class Activity(val label: String) {
        INIT("init"), MIC_VOICE("micVoice"), MIC_WEAK("micWeak"), PLAYBACK("playback"),
        SESSION("session"), RESPONSE("resp"), RESPONSE_END("respEnd"), TURN("turn"), SETTLE("settle"), BARGE("barge"), EXTEND("extend")
    }
    private var idleLast = Activity.INIT
    private var idleMaxAgeMs = 0L
    private var idlePlayback = 0L
    private var playbackEpisodeAt: Long? = null
    private var idleSrvSession = 0L
    private var idleSrvResp = 0L
    private var idleSrvRespEnd = 0L
    private var idleSrvTurn = 0L
    private var idleSrvSettle = 0L
    private var idleLogged = false
    // v0.31 reply-stall detection: user voice evidence with no following
    // server signal. Diagnostics first; no automatic reconnect yet.
    private var lastServerSignalAt = 0L
    private var lastUserVoiceAt = 0L
    private var stallLogged = false
    private var stallCount = 0L
    private var idleExtend = 0L
    private var connectStep = 1
    private var lastTransition: List<Any>? = null
    private val barge = BargeInDetector()
    private val bargeConfirmation = BargeInConfirmation()
    private val bargeFrames = ArrayDeque<ByteArray>()
    private val bargeTimes = ArrayDeque<Long>()
    private var bargeRoute: Boolean? = null
    private var bargeFire = 0L
    private var bargeCandidates = 0L
    private var bargeRestores = 0L
    private var bargePreroll = 0L
    private var echoMaxRms = 0.0
    private var echoMaxPlayRms = 0.0
    private var bargePeakPermille = 0L
    private var bargeMaxStreak = 0
    private var fail: (VoiceFailure) -> Unit = {}

    internal fun initialize(protocol: VoiceProtocol) {
        fail = protocol::fail
        if (!initialized.compareAndSet(false, true)) return
        Thread({
            try {
                if (!closing.get()) engine.start(::capture,
                    { if (!closing.get()) { audioFailed = true; protocol.fail(VoiceFailure.AUDIO_INIT); wake.trySend(Unit) } })
                initReady.complete(Unit)
            } catch (_: Exception) {
                if (!closing.get()) {
                    audioFailed = true; protocol.fail(VoiceFailure.AUDIO_INIT)
                    initReady.completeExceptionally(VoiceProtocolException(VoiceFailure.AUDIO_INIT))
                } else initReady.complete(Unit)
            }
        }, "voice-audio-init").apply { isDaemon = true; start() }
    }
    /** CallAudio releases playbackLock before entering here. Lock order is driver -> playbackLock. */
    @Synchronized private fun capture(pcm: ByteArray, gated: Boolean) {
        // F3: the firing frame first takes the normal gateDrop path, never an ordinary append.
        // Candidate PCM stays private until confirmation or natural playback end.
        if (!bargeConfirmation.active && uplink.capture(pcm, gated)) wake.trySend(Unit)
        val now = clock()
        val mic = engine.rms()
        val play = engine.playbackRms()
        val bt = engine.bluetoothRoute()
        if (bargeRoute != bt) { restoreBarge(); barge.reset(); bargeFrames.clear(); bargeRoute = bt }
        val playing = engine.audible() || engine.queuedMs() > 0
        if (gated && playing && !uplink.muted && mic > echoMaxRms) {
            echoMaxRms = mic; echoMaxPlayRms = play
        }
        val captureEligible = audioReady && uplink.ready && !ending.get() && !closing.get() &&
            !stopRequested && !remoteEnded && !audioFailed && !uplink.muted && !uplink.held &&
            !speaking && pcm.size == 1920
        val eligible = captureEligible && gated && playing
        // The detector's refractory applies to new candidates, not confirmation.
        if (captureEligible && releaseBargeIfPlaybackEnded()) {
            // This frame was withheld above; append it exactly once after the held PCM.
            if (!audioFailed && uplink.capture(pcm, false)) wake.trySend(Unit)
        } else if (bargeConfirmation.active) {
            val threshold = maxOf(if (bt) 180.0 else 280.0, play * if (bt) 0.15 else 0.25)
            when (bargeConfirmation.frame(mic, threshold, captureEligible && bargeFrames.size < 32, now)) {
                BargeInConfirmation.Verdict.RESTORE -> restoreBarge()
                BargeInConfirmation.Verdict.PENDING -> bargeFrames.addLast(pcm.copyOf())
                BargeInConfirmation.Verdict.CONFIRM -> {
                    bargeFrames.addLast(pcm.copyOf())
                    confirmBarge(mic, play, threshold, bt, now)
                }
            }
        } else {
            val decision = barge.frame(mic, play, bt, eligible, now)
            if (eligible) {
                bargePeakPermille = maxOf(bargePeakPermille, (mic * 1000 / decision.threshold).toLong())
                bargeMaxStreak = maxOf(bargeMaxStreak, decision.streak)
            }
            if (decision.streak == 0) bargeFrames.clear() else {
                bargeFrames.addLast(pcm.copyOf())
            }
            if (decision.fire) {
                bargeConfirmation.start(now, decision.threshold)
                bargeCandidates++
                if (!setPlaybackDuck(true)) restoreBarge()
                event("Voice barge: candidate=$bargeCandidates")
            }
        }
        micActivity(idleDetector.frame(mic, bt, idleEligible(gated) && pcm.size == 1920, now), now)
        publishTransition()
    }
    @Synchronized private fun restoreBarge() {
        if (!bargeConfirmation.active) return
        bargeConfirmation.reset(); bargeFrames.clear(); bargeRestores++
        setPlaybackDuck(false)
        event("Voice barge: restore=$bargeRestores")
    }
    /** Natural drain opens normal capture; it must not interrupt/reserve a response. */
    private fun releaseBargeIfPlaybackEnded(): Boolean {
        if (!bargeConfirmation.active || engine.audible() || engine.queuedMs() != 0L ||
            !idleEligible(false) || speaking) return false
        val held = bargeFrames.toList()
        bargeConfirmation.reset(); bargeFrames.clear()
        if (setPlaybackDuck(false)) {
            for (frame in held) if (uplink.capture(frame, false)) { bargePreroll++; wake.trySend(Unit) }
        }
        return true
    }
    private fun setPlaybackDuck(value: Boolean): Boolean = try {
        engine.duckPlayback(value); true
    } catch (_: Exception) {
        // Gain failures must never prevent the ending/close workers from running.
        audioFailed = true; fail(VoiceFailure.AUDIO_INIT); wake.trySend(Unit); false
    }
    private fun confirmBarge(mic: Double, play: Double, threshold: Double, bt: Boolean, now: Long) {
        val preroll = bargeFrames.toList()
        // Cancel is best effort mapper control, not a speech-model/VAD reset.
        // Supply quiet PCM before replaying the retained utterance. Missing audio
        // and a completed socket write do not establish a fresh speech boundary.
        interrupt()
        awaitingBargeCancel = gate.awaitingCancel
        uplink.beginBarge()
        bargeBoundary++; bargeQuietLeft = BARGE_QUIET_FRAMES; bargeHandoff = true
        for (frame in preroll) if (uplink.capture(frame, false, retain = true)) { bargePreroll++; wake.trySend(Unit) }
        event("Voice barge: quietStart=1 frames=$BARGE_QUIET_FRAMES")
        renewActivity(Activity.BARGE, now)
        bargeFire++
        event("Voice barge: fire=$bargeFire micRms=${mic.toLong()} playRms=${play.toLong()} thr=${threshold.toLong()} bt=${if (bt) 1 else 0}")
        while (bargeTimes.isNotEmpty() && now - bargeTimes.first() > 60_000) bargeTimes.removeFirst()
        if (bargeTimes.size == 5) bargeTimes.removeFirst()
        bargeTimes.addLast(now)
        if (bargeTimes.size >= 5) event("Voice barge: burst=1")
    }
    internal suspend fun prepared(protocol: VoiceProtocol) {
        // Readiness owns the idle clock even if a HAL call has not returned.
        // The init worker remains independent of this normal end-call path.
        while (true) {
            protocol.check()
            if (stopRequested || remoteEnded) return
            val idle = idleExpired()
            if (idle) { preparationIdle = true; return }
            if (initReady.isCompleted) { protocol.await(initReady); break }
            withTimeoutOrNull(20) {
                select<Unit> {
                    protocol.failure.onAwait { throw VoiceProtocolException(it) }
                    initReady.onAwait { }
                    remoteSignal.onAwait { }
                }
            }
        }
        protocol.check()
        if (stopRequested || remoteEnded) return
        if (audioReady || ending.get()) return
        audioReady = true
        engine.startCue()
        readyAt = clock() - started
        uplink.ready()
        event("Voice audio: ready elapsedMs=$readyAt")
        publishTransition()
    }
    fun setMuted(value: Boolean) {
        synchronized(this) {
            if (uplink.muted != value) { idleDetector.reset(); restoreBarge(); barge.reset(); bargeFrames.clear() }
            uplink.mute(value)
        }
        try { engine.muted(value) } catch (_: Exception) { fail(VoiceFailure.AUDIO_INIT) }
        publishTransition()
        wake.trySend(Unit)
    }
    fun stop() {
        stopRequested = true; uplink.stop()
        publishTransition()
        synchronized(this) { restoreBarge(); idleDetector.reset(); heldPcm.clear(); heldBytes = 0 }
        try { engine.flush() } catch (_: Exception) { fail(VoiceFailure.AUDIO_INIT) }
        wake.trySend(Unit)
    }
    fun interrupt() {
        synchronized(this) {
            // Flush the old response before restoring gain for the next turn.
            val wasCandidate = bargeConfirmation.active
            bargeConfirmation.reset()
            barge.reset(clock()); bargeFrames.clear(); speaking = false
            interruptedAt = clock()
            gate.localInterrupt(); applyFlush(); sendCancels()
            if (wasCandidate) setPlaybackDuck(false)
        }
        wake.trySend(Unit)
    }
    /** Starts in parallel with end-call ACK, never on a service/capture thread. */
    @Synchronized internal fun beginEnding(remoteDrainComplete: Boolean): CompletableDeferred<Unit> {
        if (!ending.compareAndSet(false, true)) return endComplete
        restoreBarge()
        uplink.stop(); idleDetector.reset()
        publishTransition()
        Thread({
            try {
                    if (audioReady && !audioFailed) {
                    if (!remoteDrainComplete) engine.flush()
                    engine.endCue()
                }
            } catch (_: Exception) { event("Voice cue: endFailure=1") }
            finally { endComplete.complete(Unit) }
        }, "voice-audio-end").apply { isDaemon = true; start() }
        return endComplete
    }
    @Synchronized internal fun closeAudio() {
        restoreBarge()
        uplink.stop()
        if (!closing.compareAndSet(false, true)) return
        Thread({
            try { engine.close() } catch (_: Exception) { event("Voice audio: closeFailure=1") }
            finally { audioClosed = true; event("Voice audio: closed=1") }
        }, "voice-audio-close").apply { isDaemon = true; start() }
    }
    @Synchronized internal fun onEvent(e: JsonObject) {
        lastServerSignalAt = clock()
        val kind = e.string("type")
        if (kind == "input_audio_buffer.speech_started") {
            restoreBarge()
            val now = clock()
            micActivity(idleDetector.speechStarted(engine.bluetoothRoute(), idleEligible(), now), now)
        }
        if (remoteEnded || ending.get()) return
        when (kind) {
            "hatch.voice.session" -> renewActivity(Activity.SESSION)
            "hatch.voice.switch_input_hold" -> {
                val held = e.boolean("held") ?: false
                if (held != uplink.held) { idleDetector.reset(); restoreBarge(); barge.reset(); bargeFrames.clear() }
                uplink.hold(held)
            }
            "response.created" -> renewActivity(Activity.RESPONSE)
            "response.done", "response.completed" -> renewActivity(Activity.RESPONSE_END)
            "hatch.voice.turn_started", "hatch.voice.turn_settled" -> trackTurn(e)
            "hatch.voice.input_suppressed" -> { inputSuppressed++; event("Voice input: suppressed=$inputSuppressed") }
        }
        if (kind?.contains("transcript") == true || kind == "conversation.item.input_audio_transcription.completed") {
            // Text is neither retained nor inspected. Gate words verdict only preserves SDK semantics.
            gate.words(); wordsCount++
        }
        when (kind) {
            "input_audio_buffer.speech_started" -> {
                speaking = true
            }
            "input_audio_buffer.speech_stopped" -> { speaking = false }
            "response.done", "response.completed" -> speaking = false
        }
        val wasHolding = gate.holding
        gate.event(e)
        if (!gate.awaitingCancel) awaitingBargeCancel = false
        sendCancels()
        if (gate.confirmed) interruptedAt = null
        applyFlush()
        if (wasHolding && !gate.holding) {
            if (gate.confirmed) heldPcm.forEach(::queuePcm)
            heldPcm.clear(); heldBytes = 0
        }
        publishTransition()
        wake.trySend(Unit)
    }
    @Synchronized internal fun audio(e: JsonObject, pcm: ByteArray) {
        lastServerSignalAt = clock()
        if (remoteEnded || ending.get() || pcm.isEmpty()) return
        received++; receivedBytes += pcm.size
        // SDK zero keepalives before the first real/held reply neither activate
        // playback nor renew idle. Provider fencing still observes their lineage.
        val initialSilence = !receivedAudio && heldBytes == 0 && pcm.all { it == 0.toByte() }
        val verdict = gate.audio(e)
        applyFlush()
        if (initialSilence) return
        when (verdict) {
            ReplyGate.Verdict.DROP -> fencedDrops++
            ReplyGate.Verdict.HOLD -> {
                if (heldBytes + pcm.size > MAX_PLAYBACK_BYTES) throw VoiceProtocolException(VoiceFailure.AUDIO_TOO_LARGE)
                heldPcm.add(pcm.copyOf()); heldBytes += pcm.size
            }
            ReplyGate.Verdict.PLAY -> queuePcm(pcm)
        }
    }
    private fun queuePcm(pcm: ByteArray) {
        if (pcm.isNotEmpty()) receivedAudio = true
        var offset = 0
        while (offset < pcm.size) {
            val part = pcm.copyOfRange(offset, minOf(offset + 1920, pcm.size))
            engine.receive(part)
            offset += part.size
        }
        // Enqueue itself begins the epoch fence, even if the hardware has not
        // consumed the first PCM fragment yet.
        uplink.gate(engine.localGated())
        if (engine.localGated()) idleDetector.reset()
        if (engine.audible()) renewActivity(Activity.PLAYBACK)
        publishTransition()
    }
    private fun applyFlush() {
        val (playing, waiting) = gate.takeFlush()
        if (playing) engine.flush()
        if (playing || waiting) { heldPcm.clear(); heldBytes = 0 }
    }
    private fun sendCancels() {
        while (true) {
            val response = gate.takeCancel() ?: break
            if (!remoteEnded) {
                if (cancels.trySend(response).isFailure) throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
                queuedCancels++
            }
        }
    }
    private fun trackTurn(e: JsonObject) {
        if (e.string("type") == "hatch.voice.turn_started") {
            val message = ReplyGate.identifier(e.string("submission_message_id")) ?: throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
            val item = ReplyGate.identifier(e.string("item_id")) ?: throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
            val previous = activeTurns[message] ?: settledTurns[message]
            if (previous != null) {
                if (previous != item) throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
                return
            }
            if (activeTurns.size >= 64) throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
            activeTurns[message] = item; renewActivity(Activity.TURN)
        } else {
            val message = ReplyGate.identifier(e.string("response_message_id")) ?: return
            val item = activeTurns[message] ?: return
            val complete = mutableListOf<String>()
            for ((key, value) in activeTurns) {
                if (value == item) complete.add(key)
                if (key == message) break
            }
            if (settledTurns.size + complete.size > 1024) throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
            complete.forEach { settledTurns[it] = activeTurns.remove(it)!! }
            renewActivity(Activity.SETTLE)
        }
    }
    @Synchronized internal fun remoteStop() {
        restoreBarge()
        remoteEnded = true; uplink.stop(); idleDetector.reset()
        publishTransition()
        remoteSignal.complete(Unit); wake.trySend(Unit)
    }
    internal suspend fun run(session: GadgetSession, sid: Long, protocol: VoiceProtocol, overallDeadlineMs: Long = Long.MAX_VALUE): String = coroutineScope {
        if (preparationIdle) return@coroutineScope "IDLE_TIMEOUT"
        val sending = launch {
            var pending: VoiceUplink.Frame? = null
            while (isActive && !stopRequested && !remoteEnded) {
                // One wire owner: cancellation must precede the new utterance, even
                // when its identity arrives after confirmation. Two independent
                // senders allowed all pre-roll to overtake response.cancel.
                val response = cancels.tryReceive().getOrNull()
                if (response != null) {
                    withTimeoutOrNull(1000) {
                        try { session.sendStreamBody(sid, (MuseJson.sorted(buildJsonObject {
                            put("type", "response.cancel"); put("response_id", response)
                        }) + "\n").encodeToByteArray()) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { event("Voice cancel: failed=1") }
                    }
                    synchronized(this@VoiceCallDriver) {
                        sentCancels++
                        // A tagged old identity can arrive after a fresh speech
                        // boundary released the reservation. Its late cancel
                        // still needs a full quiet interval before our speech.
                        if (bargeHandoff) { bargeBoundary++; bargeQuietLeft = BARGE_QUIET_FRAMES }
                    }
                    continue
                }
                if (synchronized(this@VoiceCallDriver) { awaitingBargeCancel }) {
                    wake.receive(); continue
                }
                val boundary = synchronized(this@VoiceCallDriver) { bargeBoundary.takeIf { bargeQuietLeft > 0 } }
                if (boundary != null) {
                    val quiet = uplink.silence()
                    try {
                        val wrote = session.sendStreamBodyGenerated(sid, canSend = {
                            synchronized(this@VoiceCallDriver) {
                                boundary == bargeBoundary && queuedCancels == sentCancels && !awaitingBargeCancel &&
                                    uplink.current(quiet, engine.localGated()) && protocol.maySend()
                            }
                        }, data = { append(quiet.pcm) })
                        if (wrote) {
                            synchronized(this@VoiceCallDriver) {
                                sent++; silenceSent++; bargeQuietSent++
                                if (boundary == bargeBoundary) bargeQuietLeft--
                            }
                            protocol.sentFrame()
                            // Pace all 600ms, including the last frame, so the
                            // peer can process cancellation before speech resumes.
                            delay(BargeInDetector.FRAME_MS)
                            synchronized(this@VoiceCallDriver) {
                                if (boundary == bargeBoundary && bargeQuietLeft == 0) event("Voice barge: quietComplete=1")
                            }
                        } else withTimeoutOrNull(20) { wake.receive() }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { protocol.fail(VoiceFailure.SEND_FAILED); wake.trySend(Unit); return@launch }
                    continue
                }
                val frame = pending ?: uplink.poll()
                if (frame == null) { wake.receive(); continue }
                pending = frame
                val pcm = frame.pcm
                val sendingBoundary = synchronized(this@VoiceCallDriver) { bargeBoundary }
                try {
                    if (session.sendStreamBodyGenerated(sid, canSend = {
                            synchronized(this@VoiceCallDriver) {
                                queuedCancels == sentCancels && !awaitingBargeCancel && bargeQuietLeft == 0 &&
                                    uplink.current(frame, engine.localGated()) && protocol.maySend()
                            }
                        }, data = { append(pcm) })) {
                        synchronized(this@VoiceCallDriver) {
                            sent++; if (frame.silent) silenceSent++ else contentSent++
                            if (sendingBoundary == bargeBoundary) bargeHandoff = false
                        }
                        protocol.sentFrame()
                        pending = null
                    } else if (!uplink.current(frame, engine.localGated()) || !protocol.maySend()) {
                        pending = null
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { protocol.fail(VoiceFailure.SEND_FAILED); wake.trySend(Unit); return@launch }
            }
        }
        try {
            while (true) {
                protocol.check()
                if (stopRequested) return@coroutineScope "MANUAL_STOP"
                if (remoteEnded) {
                    drain(protocol)
                    return@coroutineScope if (stopRequested) "MANUAL_STOP" else "REMOTE_STOP"
                }
                synchronized(this@VoiceCallDriver) {
                    // Drain can win without another capture callback. Release before timeout.
                    if (!releaseBargeIfPlaybackEnded() && (bargeConfirmation.expired(clock()) || audioFailed)) restoreBarge()
                }
                if (engine.audible()) renewActivity(Activity.PLAYBACK)
                if (!stallLogged && replyStalled()) {
                    stallLogged = true; stallCount++
                    val now = clock()
                    event("Voice stall: count=$stallCount sinceVoiceMs=${now - lastUserVoiceAt} " +
                        "sinceServerMs=${now - lastServerSignalAt} route=${if (engine.bluetoothRoute()) "bt" else "body"} " +
                        "gateDrop=${uplink.gateDrops} holdDrop=${uplink.holdDrops}")
                }
                val idle = idleExpired()
                if (idle) return@coroutineScope "IDLE_TIMEOUT"
                publishTransition()
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE") "COMPLETE"
        } finally { uplink.stop(); sending.cancel() }
    }
    private fun append(pcm: ByteArray) = (MuseJson.sorted(buildJsonObject {
        put("type", "input_audio_buffer.append")
        put("audio", Base64.getEncoder().encodeToString(pcm))
        put("send_timestamp_ms", epochMs())
    }) + "\n").encodeToByteArray()
    private suspend fun drain(protocol: VoiceProtocol) {
        val start = clock()
        val allowance = minOf(5200L, engine.queuedMs().coerceAtLeast(0) + 200)
        while (!stopRequested && clock() - start < allowance && engine.queuedMs() > 0) {
            protocol.check(); delay(20)
        }
        event("Voice playbackDrain: elapsedMs=${clock() - start} manual=${if (stopRequested) 1 else 0}")
    }
    private fun idleEligible(gated: Boolean = engine.localGated()) =
        audioReady && uplink.ready && !uplink.held && !uplink.muted && !gated &&
        !ending.get() && !closing.get() && !stopRequested && !remoteEnded && !audioFailed

    private fun micActivity(evidence: IdleActivityDetector.Evidence?, now: Long) {
        when (evidence) {
            IdleActivityDetector.Evidence.VOICE -> { lastUserVoiceAt = now; renewActivity(Activity.MIC_VOICE, now) }
            IdleActivityDetector.Evidence.WEAK -> renewActivity(Activity.MIC_WEAK, now)
            null -> Unit
        }
    }
    @Synchronized private fun renewActivity(source: Activity, at: Long? = null) {
        val now = at ?: clock()
        observeIdleAge(now)
        activity = now; idleLast = source; idleDetector.activityUpdated()
        when (source) {
            Activity.PLAYBACK -> if (playbackEpisodeAt?.let { now - it < 5_000 } != true) {
                idlePlayback++; playbackEpisodeAt = now
            }
            Activity.SESSION -> idleSrvSession++
            Activity.RESPONSE -> idleSrvResp++
            Activity.RESPONSE_END -> idleSrvRespEnd++
            Activity.TURN -> idleSrvTurn++
            Activity.SETTLE -> idleSrvSettle++
            else -> Unit
        }
    }
    private fun observeIdleAge(now: Long) { idleMaxAgeMs = maxOf(idleMaxAgeMs, now - activity) }
    @Synchronized private fun idleExpired(): Boolean {
        val now = clock()
        if (activeTurns.isNotEmpty() || now - activity < idleMs) return false
        observeIdleAge(now)
        if (!idleLogged) {
            idleLogged = true
            event("Voice idle: last=${idleLast.label} ageMs=${now - activity} micVoice=${idleDetector.micVoice} micWeak=${idleDetector.micWeak} speech=${idleDetector.serverSpeech} maxAgeMs=$idleMaxAgeMs")
        }
        return true
    }
    @Synchronized fun stats(): String {
        val now = clock()
        observeIdleAge(now)
        return "sent=$sent content=$contentSent silence=$silenceSent bargeQuiet=$bargeQuietSent bargeQuietLeft=$bargeQuietLeft inputSuppressed=$inputSuppressed ${uplink.metrics()} downCount=$received downBytes=$receivedBytes fencedDrop=$fencedDrops transcriptCount=$wordsCount readyMs=$readyAt working=${activeTurns.size} audioClosed=${if (audioClosed) 1 else 0} bargeFire=$bargeFire bargeCandidate=$bargeCandidates bargeRestore=$bargeRestores bargePreroll=$bargePreroll echoMaxRms=${echoMaxRms.toLong()} echoMaxPlayRms=${echoMaxPlayRms.toLong()} bargePeakPermille=$bargePeakPermille bargeMaxStreak=$bargeMaxStreak ${engine.diagnostics()} ${idleDetector.metrics()} idleExtend=$idleExtend idlePlayback=$idlePlayback idleSrvSession=$idleSrvSession idleSrvResp=$idleSrvResp idleSrvRespEnd=$idleSrvRespEnd idleSrvTurn=$idleSrvTurn idleSrvSettle=$idleSrvSettle idleLast=${idleLast.label} idleAgeMs=${now - activity} idleMaxAgeMs=$idleMaxAgeMs stall=$stallCount stalled=${if (replyStalled(now)) 1 else 0} route=${if (engine.bluetoothRoute()) "bt" else "body"}"
    }
    @Synchronized internal fun connectingStep(step: Int) { connectStep = step; publishTransition() }
    /** The user spoke, then nothing came back: no server event, no audio,
     * no active turn for STALL_MS. Mute/hold/playback are not stalls. */
    @Synchronized internal fun replyStalled(now: Long = clock()): Boolean =
        audioReady && !ending.get() && !closing.get() && !stopRequested && !remoteEnded && !audioFailed &&
            !uplink.muted && !uplink.held && activeTurns.isEmpty() &&
            !engine.audible() && engine.queuedMs() == 0L &&
            (interruptedAt?.let { now - it >= STALL_MS } == true ||
                (lastUserVoiceAt > 0 && lastUserVoiceAt > lastServerSignalAt &&
                now - lastUserVoiceAt >= STALL_MS && now - lastServerSignalAt >= STALL_MS))

    @Synchronized fun snapshot(): VoiceSnapshot {
        val now = clock()
        val phase = when {
            ending.get() || stopRequested || remoteEnded || closing.get() -> VoicePhase.ENDING
            !audioReady -> VoicePhase.CONNECTING
            engine.audible() || engine.queuedMs() > 0 -> VoicePhase.SPEAKING
            activeTurns.isNotEmpty() -> VoicePhase.THINKING
            else -> VoicePhase.LISTENING
        }
        return VoiceSnapshot(phase, connectStep, (now - started).coerceAtLeast(0),
            if (activeTurns.isNotEmpty()) null else (idleMs - (now - activity)).coerceAtLeast(0),
            idleMs, (overallLimitMs - (now - started)).coerceAtLeast(0), uplink.muted, engine.bluetoothRoute(), audioReady,
            replyStalled = phase == VoicePhase.LISTENING && replyStalled(now))
    }
    /** Immediate semantic transitions; the service's 500ms tick owns timer-only changes. */
    @Synchronized private fun publishTransition() {
        val s = snapshot()
        val key = listOf(s.phase, s.connectStep, s.muted, s.routeBluetooth, s.audioReady, s.replyStalled)
        if (lastTransition != key) { lastTransition = key; event("Voice state: phase=${s.phase} stalled=${if (s.replyStalled) 1 else 0}"); onSnapshot(s) }
    }
    @Synchronized fun extendIdle(): Boolean {
        val before = snapshot()
        val remaining = before.idleRemainingMs ?: return false
        if (before.phase != VoicePhase.LISTENING || !audioReady || remaining !in 1L..30_000L) return false
        // Intentional v0.11 exception: this explicit local operation renews idle by 30s.
        // The driver allows 30s to absorb UI/tap latency; UI offers it only at <=10s.
        activity = minOf(clock(), activity + 30_000L)
        idleLast = Activity.EXTEND; idleExtend++
        event("Voice idle: extend=$idleExtend beforeMs=$remaining remainingMs=${snapshot().idleRemainingMs} muted=${if (uplink.muted) 1 else 0}")
        onSnapshot(snapshot())
        return true
    }
    companion object {
        internal const val MAX_PLAYBACK_BYTES = 24000 * 2 * 5
        internal const val STALL_MS = 10_000L
        // Bounded interoperability guard, not a negotiated provider VAD setting.
        internal const val BARGE_QUIET_FRAMES = 25
    }
}
