// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Compatibility registration only. This service never captures audio. */
class DirectRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onCancel(listener: Callback) {}
    override fun onStopListening(listener: Callback) {}
}
