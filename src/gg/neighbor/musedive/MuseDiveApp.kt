// Modified 2026-12-19 for Pi Bridge Direct Test.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.app.Application
import android.content.Context
import gg.neighbor.musedive.core.link.RegistrationProfiles
import gg.neighbor.musedive.link.PairingStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import gg.neighbor.musedive.core.ui.VoiceSnapshot
import gg.neighbor.musedive.core.ui.PttProbeSnapshot

class AppStatus {
    val link = MutableStateFlow("停止")
    val pairing = MutableStateFlow("Idle")
    val pttProbe = MutableStateFlow(PttProbeSnapshot())
    val automaticPttRejections = MutableStateFlow(0L)
    @Synchronized fun rejectAutomaticPtt() { automaticPttRejections.value++ }
    val tts = MutableStateFlow(gg.neighbor.musedive.core.tts.TtsDiagnostics())
    val autoLink = MutableStateFlow(gg.neighbor.musedive.core.ui.AutoLinkResult.SKIP_ENTRY)
    val autoGrace = MutableStateFlow(false)
    /** v0.30: mode switch queued by the directtalk.set_mode command. The
     *  Activity applies it at a safe moment; latest command wins. */
    val pendingModeSwitch = MutableStateFlow<gg.neighbor.musedive.core.ui.PendingModeSwitch?>(null)
    private var modeSwitchSeq = 0L
    @Synchronized fun queueModeSwitch(target: gg.neighbor.musedive.core.ui.UiMode, nowMs: Long) {
        pendingModeSwitch.value = gg.neighbor.musedive.core.ui.PendingModeSwitch(target, nowMs, ++modeSwitchSeq)
    }
    @Synchronized fun clearModeSwitch(id: Long? = null) {
        if (id == null || pendingModeSwitch.value?.id == id) pendingModeSwitch.value = null
    }
    fun clearPttResult() {
        if (!pttProbe.value.active) pttProbe.value = PttProbeSnapshot(retryAfterMs = pttProbe.value.retryAfterMs)
    }
    private val currentVoiceSnapshot = MutableStateFlow(VoiceSnapshot())
    val voiceSnapshot = currentVoiceSnapshot.asStateFlow()
    private val snapshotEvents = MutableSharedFlow<VoiceSnapshot>(replay = 1, extraBufferCapacity = Channel.UNLIMITED)
    val voiceSnapshotEvents = snapshotEvents.asSharedFlow()
    @Synchronized fun updateVoiceSnapshot(snapshot: VoiceSnapshot) {
        currentVoiceSnapshot.value = snapshot
        // Lifecycle consumers must see ENDING -> IDLE in order even if cleanup is fast.
        // StateFlow alone may conflate those two writes while the UI thread is busy.
        check(snapshotEvents.tryEmit(snapshot))
    }
    val linkConnected = MutableStateFlow(false)
    val voice = MutableStateFlow("未実施")
    val voiceActive = MutableStateFlow(false)
    val voiceMuted = MutableStateFlow(false)
    val voiceMetrics = MutableStateFlow("")
    val voiceAudioClosed = MutableStateFlow(true)
    val voiceAdmission = MutableStateFlow("未確認")
    val voiceEnd = MutableStateFlow("未確認")
    val voiceParallel = MutableStateFlow("未確認")
    val pairingActive = MutableStateFlow(false)
    val running = MutableStateFlow(false)
    val identity = MutableStateFlow("未ペアリング")
    val logs = MutableStateFlow<List<String>>(emptyList())
    val checkpoints = MutableStateFlow<Map<String, String>>(emptyMap())
    private var refreshCount = 0

    // Callers pass fixed event labels / numeric status only. Never pass exceptions or protocol bodies.
    @Synchronized fun event(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        logs.value = (logs.value + "$time $message").takeLast(100)
        val stage = message.substringBefore(':')
        if (stage in setOf("BLE Provision", "/fetch_vms", "Noise XX", "link.register", "Refresh", "Unpaired",
            "Voice fetch", "Voice Noise", "Voice HTTP", "Voice ready", "Voice silence", "Voice end")) {
            val count = if (message == "Refresh: PASS (Keystore updated)") " #${++refreshCount}" else ""
            checkpoints.value = checkpoints.value + (stage to "$time ${message.substringAfter(':').trim()}$count")
        }
    }

    @Synchronized fun newAttempt() {
        refreshCount = 0
        checkpoints.value = emptyMap()
        event("新規ペアリング開始")
    }
}

class MuseDiveApp : Application() {
    val pairing by lazy { PairingStore(this) }
    val status = AppStatus()
    @Volatile var activityVisible = false
    val ui by lazy { UiPreferences(this) }
    var voiceUseBluetooth: Boolean
        get() = ui.voiceUseBluetooth
        set(value) { ui.voiceUseBluetooth = value }
    @Volatile var mode = RegistrationProfiles.Mode.GUIDE
    @Volatile var advForm = gg.neighbor.musedive.pairing.BlePairingPeripheral.AdvForm.OFFICIAL
    // Secrets survive Activity recreation in process memory only. No Bundle, Intent or disk copies.
    @Volatile var draftToken = ""
    @Volatile var pendingToken = ""
    @Volatile var waitingForPermission = false
    override fun onCreate() {
        super.onCreate()
        gg.neighbor.musedive.cue.Notifications.create(this)
    }
}
val Context.museDive: MuseDiveApp get() = applicationContext as MuseDiveApp
