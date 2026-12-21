// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MuseServiceFrame
import gg.neighbor.musedive.core.muse.MuseServiceFrame.Payload
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Nonblocking SideStreams adapter, also exercised with FakeMuseVm on the JVM. */
class SessionPttTransport(private val session: GadgetSession, private val current: () -> Boolean) : PttTransport {
    private val guard = Any()
    private var streamId: Long? = null
    private var closed = false
    override fun alive() = current() && session.isRegistered
    override suspend fun subscribe(emit: (PttSignal) -> Unit) {
        val decoder = PttSubscriptionDecoder(emit)
        // Shield registration through publishing the ID so cancellation cannot orphan a just-opened stream.
        withContext(NonCancellable) {
            val id = try {
                withTimeoutOrNull(8_000) {
                    session.openStream("POST", "/chat/subscribe", PttProtocol.subscribeBody(), PttProtocol.headers(true), onFrame = decoder::take)
                } ?: throw java.io.IOException("PTT_SUBSCRIBE_WRITE_FAILED")
            } catch (e: Exception) { session.close(); throw e }
            val reset = synchronized(guard) { if (!closed) streamId = id; closed }
            if (reset) session.closeStream(id, "ptt closed")
        }
        currentCoroutineContext().ensureActive()
    }
    override suspend fun send(body: ByteArray, progress: (Int, Int, Boolean) -> Unit): HttpReply? =
        session.requestChunked("POST", "/chat/stream", body, headers = PttProtocol.headers(), timeoutMs = 60_000, onProgress = progress)
    override suspend fun close() {
        val id = synchronized(guard) { closed = true; streamId.also { streamId = null } }
        if (id != null) session.closeStream(id, "ptt closed")
    }
}

/** First response keeps its body/endBody. Outputs only enqueue through the supplied callback. */
class PttSubscriptionDecoder(private val emit: (PttSignal) -> Unit) {
    private val ndjson = PttNdjson(emit)
    private var responded = false
    private var ended = false
    fun take(frame: MuseServiceFrame) {
        if (ended) return
        try {
            when (val p = frame.payload) {
                is Payload.Response -> {
                    if (!responded) {
                        responded = true; emit(PttSignal.Opened(p.response.status))
                        if (p.response.status !in 200..299) { ended = true; return }
                    }
                    ndjson.feed(p.response.body)
                    if (p.response.endBody) finish()
                }
                is Payload.Body -> if (responded) { ndjson.feed(p.chunk.data); if (p.chunk.endBody) finish() }
                is Payload.Reset -> finish()
                else -> Unit
            }
        } catch (e: Exception) { ended = true; emit(PttSignal.Failure(e)) }
    }
    private fun finish() { ndjson.finish(); ended = true; emit(PttSignal.End) }
}
