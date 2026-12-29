// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.link

import android.content.Context
import gg.neighbor.musedive.core.link.VoiceAudioEngine
import jp.seaside.pibridge.CallAudio

/** Java owns Android audio resources; the replaceable session driver owns all protocol gating. */
class AndroidVoiceAudioEngine(context: Context, private val useBluetooth: Boolean, cueEnabled: Boolean = true) : VoiceAudioEngine {
    @Volatile private var capture: (ByteArray, Boolean) -> Unit = { _, _ -> }
    @Volatile private var failure: () -> Unit = {}
    private val audio: CallAudio = CallAudio(context.applicationContext, object : CallAudio.Sink {
        override fun pcm(bytes: ByteArray) { capture(bytes, localGated()) }
        override fun failed() { failure() }
    }, { failure() }, loadCue(context, "call_start.pcm"), loadCue(context, "call_end.pcm"), cueEnabled)
    override fun start(onPcm: (ByteArray, Boolean) -> Unit, onFailure: () -> Unit) {
        capture = onPcm
        failure = onFailure
        audio.start(useBluetooth)
    }
    override fun startCue() = audio.startCue()
    override fun endCue() = audio.endCue()
    override fun receive(pcm: ByteArray) = audio.receive(pcm)
    override fun flush() = audio.flush()
    override fun duckPlayback(value: Boolean) = audio.setPlaybackDucked(value)
    override fun muted(value: Boolean) = audio.setMuted(value)
    override fun localGated(): Boolean = audio.localGated()
    override fun rms(): Double = audio.rms().toDouble()
    override fun playbackRms(): Double = audio.playbackRms()
    override fun bluetoothRoute(): Boolean = audio.bluetoothRoute()
    override fun audible(): Boolean = audio.audible()
    override fun queuedMs(): Long = audio.queuedPlaybackMs()
    override fun diagnostics(): String = "${audio.diagnostic()} rate=${audio.recordingRate()} " +
        "rms=${audio.rms()} jitterDrop=${audio.droppedDownlink()} queuedMs=${audio.queuedPlaybackMs()} ${audio.counters()}"
    override fun close() = audio.close()
    private companion object {
        fun loadCue(context: Context, file: String): ByteArray? = try {
            context.assets.open("cues/$file").use { input ->
                val bytes = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (true) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    if (bytes.size() + count > 480_000) return null
                    bytes.write(chunk, 0, count)
                }
                bytes.toByteArray()
            }
        } catch (_: Exception) { null }
    }
}
