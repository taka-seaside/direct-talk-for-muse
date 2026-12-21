// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.link

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import gg.neighbor.musedive.core.tts.*

/** Playback resources only. Never selects a communication device, starts SCO, or uses CallAudio. */
class AndroidSpeechResources(context: Context) : SpeechResources {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var focus: AudioFocusRequest? = null
    private var wake: PowerManager.WakeLock? = null
    @Synchronized override fun acquire(onLoss: () -> Unit): SpeechFocus {
        release()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(SystemTtsSpeaker.speechAttributes())
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLoss()
            }, handler).build()
        focus = request
        return try {
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                release(); SpeechFocus.FAILED
            } else {
                wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pibridge:ptt-speech").apply {
                    setReferenceCounted(false); acquire(600_000)
                }
                SpeechFocus.GRANTED
            }
        } catch (_: RuntimeException) { release(); SpeechFocus.FAILED }
    }
    override fun route(): SpeechRoute = try {
        // Connected outputs are not proof of the active route. Older APIs report UNKNOWN.
        val devices = if (Build.VERSION.SDK_INT >= 33) audio.getAudioDevicesForAttributes(SystemTtsSpeaker.speechAttributes()) else emptyList()
        when {
            devices.isEmpty() -> SpeechRoute.UNKNOWN
            devices.any { it.type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID) } -> SpeechRoute.BLUETOOTH
            devices.all { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE } -> SpeechRoute.BODY
            else -> SpeechRoute.UNKNOWN
        }
    } catch (_: RuntimeException) { SpeechRoute.UNKNOWN }
    @Synchronized override fun release() {
        val lock = wake; wake = null
        runCatching { if (lock?.isHeld == true) lock.release() }
        val request = focus; focus = null
        runCatching { if (request != null) audio.abandonAudioFocusRequest(request) }
    }
}
