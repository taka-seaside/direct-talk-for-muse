// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.link

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import gg.neighbor.musedive.core.tts.*
import java.util.Locale

/** Android standard engine only. Focus, wake and route observation belong to the Service. */
class SystemTtsSpeaker private constructor(private val delegate: EngineTtsSpeaker) : TtsSpeaker by delegate {
    constructor(context: Context, leadingSilenceMs: Long = 0) : this(EngineTtsSpeaker(
        AndroidTtsFactory(context.applicationContext),
        { Handler(Looper.getMainLooper()).post(it) }, SystemClock::elapsedRealtime,
        minOf(2000, TextToSpeech.getMaxSpeechInputLength()), leadingSilenceMs))
    companion object {
        fun speechAttributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        fun errorCategory(code: Int): TtsError = when (code) {
            TextToSpeech.ERROR_NOT_INSTALLED_YET -> TtsError.NOT_INSTALLED
            TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> TtsError.NETWORK
            TextToSpeech.ERROR_SYNTHESIS -> TtsError.SYNTHESIS
            TextToSpeech.ERROR_OUTPUT -> TtsError.OUTPUT
            TextToSpeech.ERROR_SERVICE -> TtsError.SERVICE
            TextToSpeech.ERROR_INVALID_REQUEST -> TtsError.INVALID
            else -> TtsError.UNKNOWN
        }
    }
}
private class AndroidTtsFactory(private val context: Context) : TtsEngineFactory {
    override fun available() = context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).isNotEmpty()
    override fun create(initialized: (Boolean) -> Unit): TtsEngine = AndroidTtsEngine(TextToSpeech(context) { initialized(it == TextToSpeech.SUCCESS) })
}
private class AndroidTtsEngine(private val tts: TextToSpeech) : TtsEngine {
    private var silenceSerial = 0L
    override fun japanese(): TtsAvailability = when (val language = tts.setLanguage(Locale.JAPANESE)) {
        TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED -> TtsAvailability.MISSING_JAPANESE_DATA
        else -> if (language < 0) TtsAvailability.INIT_FAILED else TtsAvailability.READY
    }
    override fun preferOfflineVoice(): TtsVoice {
        val offline = tts.voices.orEmpty().filter { it.locale.language == "ja" && !it.isNetworkConnectionRequired &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }.thenBy { it.name }).firstOrNull()
        if (offline != null && tts.setVoice(offline) != TextToSpeech.SUCCESS) return TtsVoice.UNKNOWN
        val voice = tts.voice ?: return TtsVoice.UNKNOWN
        return if (voice.isNetworkConnectionRequired) TtsVoice.NETWORK else TtsVoice.VOICE_OFFLINE
    }
    override fun configure(listener: TtsEngineListener): Boolean {
        if (tts.setAudioAttributes(SystemTtsSpeaker.speechAttributes()) != TextToSpeech.SUCCESS) return false
        return tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = listener.started(id)
            override fun onDone(id: String) = listener.done(id)
            @Deprecated("Android legacy callback")
            override fun onError(id: String) = listener.error(id, TtsError.UNKNOWN)
            override fun onError(id: String, code: Int) = listener.error(id, SystemTtsSpeaker.errorCategory(code))
            override fun onStop(id: String, interrupted: Boolean) = listener.stopped(id)
        }) == TextToSpeech.SUCCESS
    }
    override fun silence(ms: Long) { tts.playSilentUtterance(ms, TextToSpeech.QUEUE_FLUSH, "s${++silenceSerial}") }
    override fun speak(text: String, id: String) = tts.speak(text, TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.SUCCESS
    override fun stop() { tts.stop() }
    override fun shutdown() { tts.shutdown() }
}
