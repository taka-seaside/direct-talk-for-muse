// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Platform boundary. Implementations never expose engine/voice names in diagnostics. */
interface TtsEngine {
    fun japanese(): TtsAvailability
    fun preferOfflineVoice(): TtsVoice
    fun configure(listener: TtsEngineListener): Boolean
    fun silence(ms: Long)
    fun speak(text: String, id: String): Boolean
    fun stop()
    fun shutdown()
}
interface TtsEngineListener {
    fun started(id: String)
    fun done(id: String)
    fun error(id: String, error: TtsError)
    fun stopped(id: String)
}
interface TtsEngineFactory {
    fun available(): Boolean
    fun create(initialized: (Boolean) -> Unit): TtsEngine
}

/** Shared Android/JVM lifecycle. No engine lock is held across an engine call or queue call.
 * Detach under lock, dispose outside; a timed-out/late construction cannot revive an engine. */
class EngineTtsSpeaker(
    private val factory: TtsEngineFactory,
    private val post: (() -> Unit) -> Unit,
    private val now: () -> Long,
    override val maxInputLength: Int = 2000,
    private val leadingSilenceMs: Long = 0,
    private val timeoutMs: Long = 5_000,
    private val deadlineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : TtsSpeaker {
    private val initLock = Mutex()
    private val engineLock = Any()
    private var engine: TtsEngine? = null
    private var closed = false
    private var ready = false
    private var generation = 0L
    private fun usable(): TtsEngine? = synchronized(engineLock) { engine.takeIf { ready && !closed } }
    private val queue = TtsPlaybackQueue(now,
        enqueue = { text, id -> usable()?.speak(text, id) == true },
        flush = { val old = synchronized(engineLock) { engine }; old?.stop() },
        post = post,
        firstUtterance = { if (leadingSilenceMs > 0) usable()?.silence(leadingSilenceMs) },
        schedule = { ms, action ->
            val job = deadlineScope.launch { delay(ms); action() }
            val cancel: () -> Unit = { job.cancel() }
            cancel
        })
    override val speaking = queue.speaking
    override val diagnostics = queue.diagnostics
    private val listener = object : TtsEngineListener {
        override fun started(id: String) = queue.started(id)
        override fun done(id: String) = queue.done(id)
        override fun error(id: String, error: TtsError) = queue.error(id, error)
        override fun stopped(id: String) = queue.stopped(id)
    }
    override suspend fun prepare(): TtsAvailability = initLock.withLock {
        val began = now()
        fun result(a: TtsAvailability, voice: TtsVoice = TtsVoice.UNKNOWN, error: TtsError = TtsError.NONE): TtsAvailability {
            queue.configure(a, (now() - began).coerceAtLeast(0), voice, error); return a
        }
        val state = synchronized(engineLock) { closed to ready }
        if (state.first) return@withLock result(TtsAvailability.INIT_FAILED, error = TtsError.SERVICE)
        if (state.second && diagnostics.value.error == TtsError.NONE) return@withLock TtsAvailability.READY
        disposeEngine()
        val available = runCatching { factory.available() }.getOrElse {
            return@withLock result(TtsAvailability.INIT_FAILED, error = TtsError.SERVICE)
        }
        if (!available) return@withLock result(TtsAvailability.NO_ENGINE)
        val initialized = CompletableDeferred<Boolean>()
        val construction = CompletableDeferred<Unit>()
        val token = synchronized(engineLock) { ++generation }
        try {
            post {
                if (synchronized(engineLock) { closed || token != generation }) { initialized.complete(false) }
                else try {
                    val created = factory.create { initialized.complete(it) }
                    val attached = synchronized(engineLock) {
                        if (closed || token != generation) false else { engine = created; true }
                    }
                    if (!attached) dispose(created)
                    construction.complete(Unit)
                } catch (_: RuntimeException) { initialized.complete(false); construction.complete(Unit) }
            }
            val status = withTimeoutOrNull(timeoutMs) { val ok = initialized.await(); construction.await(); ok }
            if (status != true) {
                disposeEngine()
                return@withLock result(TtsAvailability.INIT_FAILED, error = if (status == null) TtsError.TIMEOUT else TtsError.INIT)
            }
            val tts = synchronized(engineLock) { engine.takeIf { !closed && token == generation } }
                ?: return@withLock result(TtsAvailability.INIT_FAILED, error = TtsError.SERVICE)
            val language = tts.japanese()
            if (language != TtsAvailability.READY) {
                disposeEngine(); return@withLock result(language)
            }
            // Voice enumeration/selection are optional OEM APIs; Japanese default is usable.
            val voice = runCatching { tts.preferOfflineVoice() }.getOrDefault(TtsVoice.UNKNOWN)
            val configured = tts.configure(listener)
            val accepted = synchronized(engineLock) {
                if (!configured || closed || token != generation) false else { ready = true; true }
            }
            if (!accepted) { disposeEngine(); result(TtsAvailability.INIT_FAILED, error = TtsError.INIT) }
            else result(TtsAvailability.READY, voice)
        } catch (e: CancellationException) { disposeEngine(); throw e }
        catch (_: RuntimeException) { disposeEngine(); result(TtsAvailability.INIT_FAILED, error = TtsError.INIT) }
    }
    override fun speak(chunks: List<String>, onDone: (TtsOutcome) -> Unit) = queue.speak(chunks, onDone)
    override fun stop() = queue.stop()
    override fun shutdown() {
        synchronized(engineLock) { closed = true }
        queue.stop(); deadlineScope.cancel(); disposeEngine()
    }
    private fun disposeEngine() {
        val old = synchronized(engineLock) {
            ready = false; generation++
            engine.also { engine = null }
        }
        if (old != null) dispose(old)
    }
    private fun dispose(old: TtsEngine) { runCatching { old.stop() }; runCatching { old.shutdown() } }
}

/** A settings refresh is read-only with respect to Service lifetime and playback. */
suspend fun refreshTtsAvailability(alive: Boolean, speechPending: Boolean, speaker: TtsSpeaker): Boolean {
    if (!alive || speechPending || speaker.speaking.value ||
        (speaker.diagnostics.value.availability == TtsAvailability.READY && speaker.diagnostics.value.error == TtsError.NONE)) return false
    speaker.prepare()
    return true
}
