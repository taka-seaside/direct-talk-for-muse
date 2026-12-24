// Modified 2026-12-19 for Pi Bridge Direct Test.
// Portions adapted from MuseDive for Android, Copyright 2026 notef.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.link

import android.Manifest
import android.content.pm.PackageManager
import android.os.PowerManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.core.tts.*
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.pairing.BlePairingPeripheral
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Owns BLE and the link independently of Activity. All user actions / terminal BLE states are serialized. */
class MuseLinkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app by lazy { museDive }
    private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var linkJob: Job? = null
    private val startReservation = PttStartReservation()
    private val pttSnapshots by lazy { PttSnapshotOwner(app.status.pttProbe) }
    private val pttProbeOwner = PttWorkerSlot<PttProbe>()
    private val pttProbe get() = pttProbeOwner.current
    private val probeActive get() = pttSession.snapshot.active || pttRecorder != null || pttProbe != null
    private val pttExpiry = PttExpiryTimer(scope, { android.os.SystemClock.elapsedRealtime() })
    private val pttSession = PttRecordingSession { android.os.SystemClock.elapsedRealtime() }
    private val pttRecorderOwner = PttWorkerSlot<AndroidPttRecorder>()
    private val pttRecorder get() = pttRecorderOwner.current
    private val voiceOwner = VoiceTaskOwner()
    @Volatile private var voiceProbe: VoiceCallSession? = null
    private val foreground by lazy { ForegroundState(::promote) }
    private val audioForeground get() = foreground.types.voice
    private val notificationLock = Any()
    private var promotedTypes: Int? = null
    private lateinit var speaker: SystemTtsSpeaker
    private val speechHandoff = SpeechHandoff()
    private val speech: PttSpeechSession by lazy { PttSpeechSession(scope, speaker, AndroidSpeechResources(this),
        post = { action -> actions.trySend { action() } },
        current = { id -> !quitting && !destroyed && pttSession.acceptsSpeech(id) },
        onSpeaking = { id, d -> if (pttSession.speaking(id, d)) publishPtt() },
        onFinished = { id, result -> speechControl.finished(id, result) }) }
    private val speechControl: PttSpeechControl by lazy { PttSpeechControl(pttSession, speechHandoff, speech, ::publishPtt,
        terminal = { result ->
            app.status.event("PTT speech: outcome=${result.outcome} notice=${result.notice} ${result.diagnostics}")
            if (result.cue && app.ui.cueEnabled) PttTones.play(PttCueKind.COMPLETE)
        }, fallback = { if (app.ui.cueEnabled) PttTones.play(PttCueKind.COMPLETE) }) }
    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PTT_SPEAK_STOP) stopSpeechControl()
            if (intent?.action == VOICE_EXTEND) extendVoiceControl()
        }
    }
    private var callWake: PowerManager.WakeLock? = null
    @Volatile private var callStopRequested = false
    private var wakeAcquired = 0
    private var wakeReleased = 0
    private val voiceLink = VoiceLinkObservation()
    @Volatile private var normalConnected = false
    @Volatile private var connection: GadgetConnection? = null
    private var peripheral: BlePairingPeripheral? = null
    private var bleObserver: Job? = null
    private val defaultNetwork = DefaultNetwork()
    // v0.36: mic FGS type retained across an explicit mode-switch
    // transition so starting the next mic user screen-off needs no
    // background mic-FGS promotion. Bounded; released on use/expiry.
    @Volatile private var micRetainUntilMs = 0L
    // v0.42: session whose automatic PTT completion opened the bounded
    // mic-retention window for a consecutive pocket trigger.
    @Volatile private var micRetainSessionId = -1L
    @Volatile private var quitting = false
    @Volatile private var destroyed = false
    // Set the moment QUIT/FORGET arrives, before the serialized action runs:
    // a link expiry racing the queue must not notify or clear over the user action.
    @Volatile private var stopping = false
    @Volatile private var linkGeneration = 0L
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val moved = defaultNetwork.available(network.networkHandle)
            if (moved) pttProbe?.cancel(PttResult.LINK_LOST)
            actions.trySend {
                if (moved) { stopPtt(PttResult.LINK_LOST); stopVoice(immediate = true); connection?.networkChanged() }
                else if (!normalLinkMaintenanceBlocked(pttSession.snapshot.phase)) connection?.reconnectNow() // v0.34: reconnect during calls too
            }
        }
        override fun onLost(network: Network) {
            pttProbe?.cancel(PttResult.LINK_LOST)
            actions.trySend { stopPtt(PttResult.LINK_LOST); stopVoice(immediate = true) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        instance = this
        speaker = SystemTtsSpeaker(applicationContext)
        val controlFilter = IntentFilter(PTT_SPEAK_STOP).apply { addAction(VOICE_EXTEND) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(controlReceiver, controlFilter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(controlReceiver, controlFilter)
        scope.launch { speaker.prepare() }
        scope.launch { speaker.diagnostics.collect { d ->
            app.status.tts.value = d
            actions.trySend {
                val id = pttSession.snapshot.sessionId
                if (pttSession.snapshot.phase == PttPhase.SPEAKING) {
                    pttSession.speechProgress(id, speech.diagnostics()); publishPtt()
                }
            }
        } }
        scope.launch {
            for (action in actions) {
                try { action() } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    app.status.event("操作失敗: 保存/端末設定を確認してください")
                    app.status.link.value = "操作失敗（忘れる、またはQuitが可能）"
                    if (voiceProbe == null && audioForeground) {
                        finishVoiceForeground()
                        app.status.voiceAudioClosed.value = true
                        app.status.voiceActive.value = false
                        app.status.voice.value = "起動失敗"
                        app.status.updateVoiceSnapshot(VoiceSnapshot())
                    }
                }
            }
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: START
        if (action == VOICE_EXTEND) {
            extendVoiceControl()
            if (!app.status.running.value) stopSelf()
            return START_NOT_STICKY
        }
        // This action must not promote/reconnect or change any non-speaking state.
        if (action == PTT_SPEAK_STOP) { stopSpeechControl(); return START_NOT_STICKY }
        if (action in setOf(QUIT, FORGET)) stopping = true
        if (action in setOf(QUIT, FORGET, PTT_DISCARD)) { interruptSpeech(); pttReplyNotice = null }
        val pttId = intent?.getLongExtra("pttSession", -1) ?: -1
        val automatic = action == PTT_PROBE && intent?.getBooleanExtra("automaticPtt", false) == true
        val modeSwitch = intent?.getBooleanExtra("modeSwitch", false) == true
        val assistTrigger = intent?.getBooleanExtra("assistTrigger", false) == true
        if (action in setOf(PTT_STOP, PTT_PROBE_CANCEL)) {
            if (pttSession.request(pttId, if (action == PTT_STOP) StopReason.USER_STOP else StopReason.USER_CANCEL))
                pttRecorder?.unblock()
        }
        if (action in setOf(QUIT, FORGET)) {
            speechHandoff.clear(); pttSession.discard(); publishPtt(); pttRecorder?.unblock(); pttProbe?.cancel()
            app.status.clearModeSwitch()
        }
        if (probeActive && action in setOf(PAIR, STOP_PAIR, RECONNECT, REFRESH)) {
            app.status.event("PTT: BUSY"); return START_NOT_STICKY
        }
        if (action == PTT_PROBE && !startReservation.reserve(PttStartReservation.Owner.PTT) { pttEligible(replaceSpeech = true, automatic = automatic, modeSwitch = modeSwitch, assistTrigger = assistTrigger) }) {
            if (modeSwitch) releaseMicRetentionInternal("ptt-rejected")
            rejectPttStart(automatic)
            if (!app.status.running.value) stopSelf()
            return START_NOT_STICKY
        }
        if (action == PTT_RETRY && !startReservation.reserve(PttStartReservation.Owner.PTT) {
            !quitting && !destroyed && !probeActive && !voiceOwner.busy && !app.status.voiceActive.value &&
                app.status.voiceAudioClosed.value && !app.status.pairingActive.value &&
                pttSession.snapshot.sessionId == pttId && pttSession.snapshot.phase == PttPhase.RETRY_PENDING
        }) return START_NOT_STICKY
        // Permission checks and typed FGS promotion precede every worker/audio initialization.
        if (action == VOICE_TEST) {
            if (!startReservation.reserve(PttStartReservation.Owner.VOICE) {
                !quitting && !destroyed && (app.activityVisible || modeSwitch || assistTrigger) && !app.status.voiceActive.value && !voiceOwner.busy && (!probeActive || speechControl.pending) &&
                app.status.voiceAudioClosed.value && app.pairing.paired.value && !app.status.pairingActive.value &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
                (Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
            }) {
                app.status.event("Voice: START_REJECTED visible=${app.activityVisible} gate=${when { modeSwitch -> "explicit-command"; assistTrigger -> "assist-trigger"; else -> "visible" }}")
                if (!app.status.running.value) stopSelf()
                return START_NOT_STICKY
            }
            callStartedAt = System.currentTimeMillis()
            if (!foreground.voice(true)) {
                startReservation.release(PttStartReservation.Owner.VOICE)
                if (!app.status.running.value) stopSelf()
                return START_NOT_STICKY
            }
            foreground.capture(false); micRetainUntilMs = 0L
            interruptSpeech(); pttReplyNotice = null
            callStartedAt = System.currentTimeMillis()
            callStopRequested = false
            app.status.voiceActive.value = true
            app.status.voice.value = "起動中"
            app.status.updateVoiceSnapshot(VoiceSnapshot(phase = VoicePhase.CONNECTING))
        } else if (action == PTT_PROBE) {
            if (foreground.capture(true)) { foreground.voice(false); micRetainUntilMs = 0L }
            if (!foreground.types.microphone) {
                rejectPttStart(automatic)
                startReservation.release(PttStartReservation.Owner.PTT)
                if (!app.status.running.value) stopSelf()
                return START_NOT_STICKY
            }
            interruptSpeech()
        } else if (action == PTT_RETRY) {
            if (!foreground.media(true)) {
                startReservation.release(PttStartReservation.Owner.PTT)
                if (!app.status.running.value) stopSelf()
                return START_NOT_STICKY
            }
        } else if (!foreground.refresh()) {
            if (!app.status.running.value) stopSelf()
            return START_NOT_STICKY
        }
        app.status.running.value = true
        if (action in setOf(PAIR, STOP_PAIR, FORGET, RECONNECT, REFRESH, QUIT)) pttProbe?.cancel()
        // Drain is interruptible even while the serialized action queue waits for cleanup.
        if (action == VOICE_STOP) {
            callStopRequested = true
            app.status.voice.value = "STOPPING"
            voiceProbe?.stop()
        }
        if (action == VOICE_MUTE && voiceProbe?.snapshot()?.phase in listOf(VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)) {
            app.status.voiceMuted.value = !app.status.voiceMuted.value
            voiceProbe?.setMuted(app.status.voiceMuted.value)
        }
        if (action == VOICE_INTERRUPT) voiceProbe?.interrupt()
        val queued = actions.trySend {
            try {
                if (!quitting && !destroyed) when (action) {
                    PAIR -> startPairing()
                    PTT_PROBE -> startPtt(automatic, modeSwitch, assistTrigger)
                    PTT_PROBE_CANCEL, PTT_STOP -> Unit
                    PTT_RETRY -> {
                        val retry = pttSession.retry(pttId)
                        publishPtt()
                        if (retry) sendPtt(pttId)
                    }
                    PTT_DISCARD -> if (!probeActive && pttSession.discard(pttId)) { speechHandoff.clear(); publishPtt() }
                    VOICE_TEST -> { stopPtt(); startVoice() }
                    VOICE_STOP -> { voiceProbe?.stop(); app.status.event("Voice: stop_requested") }
                    VOICE_MUTE -> Unit
                    VOICE_INTERRUPT -> Unit
                    STOP_PAIR -> { stopVoice(); stopPairing(); if (!app.pairing.paired.value) shutdown() else restartLink() }
                    FORGET -> {
                        stopPtt()
                        stopVoice(immediate = true)
                        stopPairing()
                        stopLink()
                        app.pairing.clear()
                        Notifications.cancelPairAgain(this@MuseLinkService)
                        app.status.identity.value = "未ペアリング"
                        app.status.event("ローカルペアリング破棄")
                        shutdown()
                    }
                    QUIT -> shutdown()
                    RECONNECT, REFRESH -> { stopPtt(PttResult.LINK_LOST); stopVoice(); restartLink(action == REFRESH) }
                    START -> {
                        // Normal link START never reads/writes auto-call entry/grace/cleanup state.
                        if (peripheral == null && !app.status.pairingActive.value && linkJob?.isActive != true) restartLink()
                        app.status.event("Link: start_checked")
                    }
                    else -> Unit
                }
                else if (action == PTT_PROBE) rejectPttStart(automatic)
            } finally { releaseStartReservation(action); releaseUnusedPttForeground(action) }
        }
        if (queued.isFailure && action == PTT_PROBE) rejectPttStart(automatic)
        if (queued.isFailure) { releaseStartReservation(action); releaseUnusedPttForeground(action) }
        return START_NOT_STICKY
    }

    private fun releaseUnusedPttForeground(action: String) {
        if (action in setOf(PTT_PROBE, PTT_RETRY) && pttRecorder == null && !quitting && !destroyed) {
            foreground.releasePtt(pttSession.snapshot.phase, capturing = false)
        }
    }

    private fun releaseStartReservation(action: String) {
        when (action) {
            PTT_PROBE, PTT_RETRY -> startReservation.release(PttStartReservation.Owner.PTT)
            VOICE_TEST -> startReservation.release(PttStartReservation.Owner.VOICE)
        }
    }

    private fun promote(requested: ForegroundTypes): Boolean = synchronized(notificationLock) {
      try {
        val audio = requested.audio
        val media = requested.playback
        val types = (if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) or
            (if (audio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
            (if (media) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        if (app.status.running.value && types == promotedTypes) return@synchronized true
        val model = notificationModel()
        val notification = Notifications.link(this, model, callStartedAt)
        if (Build.VERSION.SDK_INT >= 29) startForeground(Notifications.ID_LINK, notification, types)
        else startForeground(Notifications.ID_LINK, notification)
        promotedTypes = types
        lastNotification = model
        app.status.event("FGS: microphone=$audio media=$media result=PASS")
        true
    } catch (e: RuntimeException) {
        app.status.event("FGS: result=BLOCKED")
        app.status.event("FGS開始失敗: アプリを開いて開始してください")
        false
      }
    }

    private fun extendVoiceControl() {
        val probe = voiceProbe ?: return
        if (VoiceExtendConditions(app.status.voiceActive.value, quitting, destroyed,
                callStopRequested, probe.snapshot()).allowed) probe.extendIdle()
    }

    private var notificationJob: Job? = null
    private var lastNotification: NotificationUiState? = null
    /** PTT reply body for the notification only. Never logged or put in snapshots. */
    @Volatile private var pttReplyNotice: Pair<Long, String>? = null
    private var callStartedAt = 0L
    private fun notificationModel(): NotificationUiState = NotificationUiState.link(
        app.status.pttProbe.value, app.pairing.paired.value, normalConnected,
        android.os.SystemClock.elapsedRealtime(), app.status.voiceSnapshot.value,
        app.status.voiceActive.value, NotificationUiState.standbyLabel(app.status.link.value, app.status.pairing.value),
        pttReplyNotice?.takeIf { it.first == app.status.pttProbe.value.sessionId }?.second)
    private fun refreshNotification() {
        synchronized(notificationLock) {
            val latest = notificationModel()
            if (latest != lastNotification && !quitting && !destroyed) {
                lastNotification = latest
                getSystemService(NotificationManager::class.java).notify(Notifications.ID_LINK,
                    Notifications.link(this@MuseLinkService, latest, callStartedAt))
            }
        }
    }
    private fun followNotification() {
        if (notificationJob != null) return
        notificationJob = scope.launch {
            combine(app.status.link, app.status.pairing, app.status.voiceSnapshot, app.status.voiceActive, app.status.pttProbe) { _, _, _, _, _ -> notificationModel() }.collect { refreshNotification() }
        }
    }

    private suspend fun startPairing() {
        stopPtt()
        if (voiceOwner.busy) {
            app.pendingToken = ""
            app.draftToken = ""
            app.status.event("ペアリング開始を拒否: voice判定中")
            return
        }
        followNotification()
        if (peripheral != null) {
            app.draftToken = ""
            app.pendingToken = ""
            app.status.event("ペアリング開始を拒否: 待ち受け中")
            return
        }
        val token = app.pendingToken.also { app.pendingToken = "" }
        if (gg.neighbor.musedive.core.pairing.PairingStart.pasted(token) == null) {
            app.status.event("SDKトークン未入力/形式エラー")
            shutdown()
            return
        }
        app.status.newAttempt()
        // Keep the existing encrypted pairing until the new validated record is saved.
        stopLink()
        val ble = try { BlePairingPeripheral(applicationContext, token, app.advForm, replaceExisting = app.pairing.paired.value) } catch (e: RuntimeException) {
            app.status.pairing.value = "Failed (initialization)"
            app.status.event("BLE初期化失敗")
            shutdown()
            return
        }
        peripheral = ble
        bleObserver = scope.launch {
            ble.state.collect { state ->
                if (state is BlePairingPeripheral.State.Paired) Notifications.cancelPairAgain(this@MuseLinkService)
                app.status.pairingActive.value = state is BlePairingPeripheral.State.Idle || state is BlePairingPeripheral.State.Starting || state is BlePairingPeripheral.State.Advertising || state is BlePairingPeripheral.State.Connected
                app.status.pairing.value = when (state) {
                    is BlePairingPeripheral.State.Paired -> "Paired"
                    is BlePairingPeripheral.State.Failed -> "Failed (${state.reason})"
                    else -> state.javaClass.simpleName
                }
                if (state is BlePairingPeripheral.State.Paired || state is BlePairingPeripheral.State.Failed) {
                    actions.trySend {
                        if (peripheral === ble) {
                            if (state is BlePairingPeripheral.State.Paired) { stopPairing(preserveState = true); restartLink() }
                            else {
                                stopPairing(preserveState = true)
                                if (!app.pairing.paired.value) shutdown() else restartLink()
                            }
                        }
                    }
                }
            }
        }
        try { ble.start() } catch (e: RuntimeException) { ble.stop(BlePairingPeripheral.State.Failed("bluetooth_permission_or_stack")) }
    }

    private fun stopPairing(preserveState: Boolean = false) {
        peripheral?.stop()
        peripheral = null
        bleObserver?.cancel()
        bleObserver = null
        app.status.pairingActive.value = false
        if (!preserveState) app.status.pairing.value = "Idle"
    }

    private fun updateVoiceLink() {
        val value = voiceLink.label()
        if (app.status.voiceParallel.value != value) {
            app.status.voiceParallel.value = value
            app.status.event("Voice Link: $value")
        }
    }

    private suspend fun startVoice() {
        if (probeActive || voiceOwner.busy || peripheral != null || app.status.pairingActive.value || !app.pairing.paired.value || !app.status.voiceAudioClosed.value) {
            app.status.event("Voice: START_REJECTED")
            finishVoiceForeground()
            app.status.voiceActive.value = false
            app.status.updateVoiceSnapshot(VoiceSnapshot())
            return
        }
        val record = app.pairing.load() ?: run {
            finishVoiceForeground(); app.status.voiceActive.value = false; app.status.updateVoiceSnapshot(VoiceSnapshot()); return
        }
        followNotification()
        app.status.voiceAdmission.value = "判定中"
        app.status.voiceEnd.value = "未確認"
        app.status.voiceMuted.value = false
        app.status.voiceAudioClosed.value = false
        app.status.voiceMetrics.value = "音声初期化とadmissionを並行処理中"
        voiceLink.begin(normalConnected)
        updateVoiceLink()
        val engine = AndroidVoiceAudioEngine(this, app.ui.voiceUseBluetooth, app.ui.cueEnabled)
        val probe = VoiceCallSession(record, OkHttpMuseHttp(), OkHttpSockets(), BuildConfig.VERSION_NAME,
            engine = engine, normalVm = connection?.selectedVmId, onEvent = app.status::event,
            idleMs = app.ui.idleSeconds * 1000L, onSnapshot = app.status::updateVoiceSnapshot,
            onResult = { result ->
                app.status.voiceAdmission.value = if (result.admission) "PASS" else "FAIL (${result.reason})"
                app.status.voiceEnd.value = if (result.endCall) "PASS" else "ACK未確認 / 未送信"
            })
        voiceProbe = probe
        if (callStopRequested) probe.stop()
        try {
            synchronized(this) {
                callWake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "pibridge:voice").apply { setReferenceCounted(false); acquire(1_860_000) }
                wakeAcquired++
                app.status.event("Voice wake: acquired=$wakeAcquired released=$wakeReleased")
            }
        } catch (_: RuntimeException) {
            app.status.event("Voice wake: FAILED")
            // Session still owns symmetric engine/transport cleanup on cancellation.
            probe.stop()
        }
        voiceOwner.start(scope, paired = true, pairing = false) {
            val metrics = scope.launch {
                val began = System.nanoTime()
                while (isActive) {
                    app.status.voiceMetrics.value = "durationMs=${(System.nanoTime()-began)/1_000_000} " +
                        probe.stats()
                    app.status.updateVoiceSnapshot(probe.snapshot())
                    delay(500)
                }
            }
            try {
                app.status.voice.value = "接続中 / 通話（最長30分）"
                probe.run()
            } finally {
                callStopRequested = true
                metrics.cancel()
                app.status.voiceMetrics.value = probe.stats()
                voiceLink.finish()
                updateVoiceLink()
                app.status.voice.value = "STOPPING（音声資源解放待ち）"
                app.status.updateVoiceSnapshot(probe.snapshot().copy(phase = VoicePhase.ENDING))
                // End-call completion is already visible; resource release is a separate lifecycle axis.
                withContext(NonCancellable) {
                    while (!probe.audioClosed) delay(100)
                }
                finishVoiceForeground()
                app.status.voiceAudioClosed.value = true
                app.status.event("Voice audio: closed=1")
                app.status.voice.value = "終了"
                app.status.voiceActive.value = false
                app.status.updateVoiceSnapshot(VoiceSnapshot())
                if (voiceProbe === probe) voiceProbe = null
            }
        }
    }

    private fun pttEligible(session: GadgetSession? = connection?.session, replaceSpeech: Boolean = false, automatic: Boolean = false, modeSwitch: Boolean = false, assistTrigger: Boolean = false): Boolean {
        if (automatic) return !quitting && !destroyed && PttRecordingConditions(
            app.pairing.paired.value,
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
                (Build.VERSION.SDK_INT < 31 || (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED)) &&
                (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
            // v0.42: an assist/voice-command trigger is an explicit user
            // action, like the v0.36 mode-switch command; it may start
            // with the screen off. Manual/launcher paths still need visible.
            app.activityVisible || modeSwitch || assistTrigger, app.status.voiceActive.value || voiceOwner.busy || !app.status.voiceAudioClosed.value ||
                app.status.voiceSnapshot.value.phase != VoicePhase.IDLE,
            peripheral != null || app.status.pairingActive.value, probeActive,
            android.os.SystemClock.elapsedRealtime() < app.status.pttProbe.value.retryAfterMs, pttSession.snapshot.phase).allowed
        return !quitting && !destroyed &&
        app.activityVisible && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        (Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) &&
        PttStartConditions(app.pairing.paired.value, normalConnected, session?.isRegistered == true,
            app.status.voiceActive.value || voiceOwner.busy || !app.status.voiceAudioClosed.value ||
                app.status.voiceSnapshot.value.phase != VoicePhase.IDLE,
            peripheral != null || app.status.pairingActive.value,
            probeActive && !(replaceSpeech && speechControl.pending), app.status.autoGrace.value,
            android.os.SystemClock.elapsedRealtime() < app.status.pttProbe.value.retryAfterMs).allowed
    }

    private val completionStamp = PttCompletionStamp()
    @Synchronized private fun publishPtt() {
        if (pttSession.snapshot.phase != PttPhase.RETRY_PENDING) {
            pttExpiry.cancel()
        }
        pttSnapshots.publish(completionStamp.publish(pttSession.snapshot, app.activityVisible))
        // v0.35: thinking tone only while waiting for the PTT reply. Every
        // phase change funnels through publishPtt, so speaking, failure,
        // timeout, cancel and quit all stop it here.
        if (PttThinkingTonePolicy.shouldPlay(pttSession.snapshot.phase == PttPhase.WAITING_REPLY,
                app.ui.cueEnabled, app.ui.thinkingToneEnabled) && !quitting && !destroyed)
            PttThinkingTone.start(pttSession.snapshot.recording.actualRoute)
        else PttThinkingTone.stop()
        if (app.status.running.value && !quitting && !destroyed) {
            foreground.media(pttForegroundMedia(pttSession.snapshot.phase))
            // v0.36: mic type is retained through an active PTT turn
            // (send/wait/speak) so an explicit switch to call can start
            // screen-off without background mic-FGS promotion. Release
            // at the terminal phase unless a switch is queued/retained.
            val phase = pttSession.snapshot.phase
            // v0.42: after an automatic PTT turn completes, keep the mic
            // FGS type for a bounded window so a consecutive pocket
            // trigger needs no background mic-FGS promotion (which the
            // OS can block screen-off). Once per session; the expiry
            // below releases it. Tradeoff: mic indicator may stay up to
            // 180s after the turn, bounded like the v0.36 retention.
            if (phase in setOf(PttPhase.COMPLETED, PttPhase.IDLE) &&
                pttSession.snapshot.automatic && foreground.types.microphone &&
                micRetainSessionId != pttSession.snapshot.sessionId &&
                app.status.pendingModeSwitch.value == null) {
                micRetainSessionId = pttSession.snapshot.sessionId
                micRetainUntilMs = android.os.SystemClock.elapsedRealtime() + 180_000
                app.status.event("FGS: mic-retained reason=auto-ptt-window visible=${app.activityVisible}")
                scope.launch {
                    delay(180_000)
                    if (android.os.SystemClock.elapsedRealtime() >= micRetainUntilMs &&
                        app.status.pendingModeSwitch.value == null &&
                        pttSession.snapshot.phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED, PttPhase.RETRY_PENDING))
                        actions.trySend { releaseMicRetentionInternal("auto-ptt-window-expired") }
                }
            }
            if (phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED, PttPhase.RETRY_PENDING) &&
                !app.status.voiceActive.value && app.status.pendingModeSwitch.value == null &&
                android.os.SystemClock.elapsedRealtime() >= micRetainUntilMs && foreground.types.microphone) {
                foreground.capture(false)
                app.status.event("FGS: mic-released reason=ptt-terminal phase=$phase")
            }
        }
    }

    private fun releaseMicRetentionInternal(reason: String) {
        micRetainUntilMs = 0L; micRetainSessionId = -1L
        if (!quitting && !destroyed && !app.status.voiceActive.value && pttRecorder == null) {
            foreground.voice(false); foreground.capture(false)
            app.status.event("FGS: mic-released reason=$reason")
        }
    }
    fun retainMicForModeSwitchInternal() {
        micRetainUntilMs = android.os.SystemClock.elapsedRealtime() + 60_000
        app.status.event("FGS: mic-retained reason=mode-switch-ptt visible=${app.activityVisible}")
        scope.launch {
            delay(60_000)
            if (android.os.SystemClock.elapsedRealtime() >= micRetainUntilMs &&
                app.status.pendingModeSwitch.value == null)
                actions.trySend { releaseMicRetentionInternal("retain-expired") }
        }
    }

    private fun stopSpeechControl() {
        if (pttSession.snapshot.phase != PttPhase.SPEAKING) return
        interruptSpeech()
    }
    private fun interruptSpeech() { speechControl.interrupt() }

    private fun discardPttControl(id: Long) {
        actions.trySend {
            if (id != pttSession.snapshot.sessionId) return@trySend
            interruptSpeech()
            if (!probeActive && pttSession.discard(id)) { speechHandoff.clear(); publishPtt() }
        }
    }
    private fun refreshTtsControl() {
        actions.trySend {
            refreshTtsAvailability(!quitting && !destroyed, speechControl.pending, speaker)
        }
    }

    private fun rejectPttStart(automatic: Boolean) {
        if (automatic) app.status.rejectAutomaticPtt()
        app.status.event("PTT: START_REJECTED")
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun startPtt(automatic: Boolean = false, modeSwitch: Boolean = false, assistTrigger: Boolean = false) {
        if (!pttEligible(automatic = automatic, modeSwitch = modeSwitch, assistTrigger = assistTrigger)) {
            foreground.capture(false)
            if (modeSwitch) releaseMicRetentionInternal("ptt-rejected")
            app.status.event("PTT: rejected visible=${app.activityVisible} gate=${when { modeSwitch -> "explicit-command"; assistTrigger -> "assist-trigger"; else -> "visible" }}")
            rejectPttStart(automatic); return
        }
        val id = pttSession.begin(app.ui.voiceUseBluetooth, automatic) ?: run {
            foreground.capture(false); rejectPttStart(automatic); return
        }
        pttReplyNotice = null
        val recorder = AndroidPttRecorder(applicationContext, app.ui.voiceUseBluetooth, app.ui.cueEnabled, pttSession.stop, automatic,
            sessionActive = { !quitting && !destroyed && pttSession.acceptsCapture(id) }) {
            if (pttSession.interruptRecording(id)) publishPtt()
        }
        pttRecorderOwner.attach(recorder)
        publishPtt(); followNotification()
        scope.launch(start = CoroutineStart.ATOMIC) {
            // Detach only after capture's finally releases all native resources. Never wait on actions.
            val result = try { recorder.capture(
                { d -> actions.trySend { pttSession.recording(id, d); publishPtt() } },
                { d -> actions.trySend { pttSession.preparing(id, d); publishPtt() } }) }
                finally { pttRecorderOwner.finish(recorder) }
            actions.trySend {
                // v0.36: keep mic FGS type through send/wait/speak;
                // publishPtt releases it at the terminal phase.
                val send = pttSession.captured(id, result)
                app.status.event("PTT recording: ${result.diagnostics}")
                if (result.diagnostics.stopReason == StopReason.NO_SPEECH_AUTO_CANCEL && app.ui.cueEnabled) PttTones.play(PttCueKind.COMPLETE)
                publishPtt()
                if (send && !quitting && !destroyed) sendPtt(id)
            }.also { if (it.isFailure) result.wav?.fill(0) }
        }
    }

    private fun sendPtt(id: Long) {
        val owner = connection
        val session = owner?.session
        val hasWav = pttSession.snapshot.sessionId == id && pttSession.snapshot.hasPendingWav
        val record = runCatching { app.pairing.load() }.getOrNull()
        if (session == null || !session.isRegistered || !normalConnected || !hasWav || record == null) {
            pttSession.unavailable(id); publishPtt(); schedulePttExpiry(id); return
        }
        val transport = SessionPttTransport(session) { connection === owner && owner.session === session && normalConnected }
        val probe = PttProbe(transport, record.nodeId, now = { android.os.SystemClock.elapsedRealtime() },
            onSnapshot = { p -> actions.trySend {
                speechControl.snapshot(id, p)
            } }, onEvent = app.status::event,
            onReply = { result, text ->
                if (!quitting && !destroyed && pttSession.snapshot.sessionId == id) {
                    val partial = result in setOf(PttResult.PARTIAL_TIMEOUT, PttResult.PARTIAL_STREAM)
                    val body = text.trim().take(4000)
                    if (body.isNotEmpty()) {
                        pttReplyNotice = id to if (partial) "（途中までの返信）\n$body" else body
                        actions.trySend { refreshNotification() }
                    }
                }
                val chunks = TtsText.chunks(text, result in setOf(PttResult.PARTIAL_TIMEOUT, PttResult.PARTIAL_STREAM), speaker.maxInputLength).toMutableList()
                try {
                    if (speechControl.offer(id, chunks) { !quitting && !destroyed && pttSession.snapshot.sessionId == id }) {
                        val queued = actions.trySend {
                            speechControl.consume(id)
                        }
                        if (queued.isFailure) speechHandoff.clear()
                    }
                } finally { chunks.clear() }
            })
        val retryCount = pttSession.snapshot.retryCount
        pttProbeOwner.attach(probe)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                probe.runWithWav({ pttSession.wav(id) ?: throw CancellationException("PTT input expired") }, message = null, onAcknowledged = { actions.trySend { pttSession.acknowledge(id); publishPtt() } })
            } finally {
                pttProbeOwner.finish(probe)
            }
            val out = probe.snapshot
            app.status.event(pttResultDiagnostic(out, retryCount))
            actions.trySend { schedulePttExpiry(id) }
            app.status.pttProbe.releasePttCooldown(probe.snapshot.retryAfterMs, { android.os.SystemClock.elapsedRealtime() })
            actions.trySend { pttSession.releaseCooldown(probe.snapshot.retryAfterMs); publishPtt() }
        }
    }

    private fun schedulePttExpiry(id: Long) {
        if (pttSession.snapshot.sessionId != id) return
        val deadline = pttSession.snapshot.pendingUntilMs
        pttExpiry.schedule(deadline, post = { expire -> actions.trySend { expire() } }) {
            if (pttSession.snapshot.sessionId == id && pttSession.snapshot.pendingUntilMs == deadline && pttSession.expire()) publishPtt()
        }
    }

    private suspend fun stopPtt(reason: PttResult = PttResult.CANCELLED) {
        // Local capture survives link changes. Only explicit teardown discards its generation.
        if (reason == PttResult.LINK_LOST && pttRecorder != null) return
        if (reason == PttResult.CANCELLED) { speech.stop(); speechHandoff.clear(); pttSession.discard(); pttRecorder?.unblock(); publishPtt() }
        pttProbe?.cancel(reason)
        withTimeoutOrNull(2_500) { while (pttRecorder != null || pttProbe != null) delay(25) }
    }

    @Synchronized private fun releaseCallWake() {
        val lock = callWake ?: return
        if (lock.isHeld) lock.release()
        callWake = null
        wakeReleased++
        app.status.event("Voice wake: acquired=$wakeAcquired released=$wakeReleased")
    }
    private fun finishVoiceForeground() {
        releaseCallWake()
        if (quitting || destroyed) return
        if (app.status.pendingModeSwitch.value?.target == UiMode.PTT ||
            android.os.SystemClock.elapsedRealtime() < micRetainUntilMs) {
            app.status.event("FGS: mic-retained reason=mode-switch-ptt visible=${app.activityVisible}")
            return
        }
        foreground.voice(false)
    }
    private suspend fun stopVoice(immediate: Boolean = false) {
        val probe = voiceProbe ?: return
        app.status.voice.value = "STOPPING"
        probe.stop()
        if (immediate) probe.close()
        // Never force-close a healthy end-call just because the audio close is still pending.
        withTimeoutOrNull(10_500) {
            while (probe.result == null) delay(25)
        }
    }

    private suspend fun stopLink() {
        linkGeneration++
        // Routine reconnect/refresh must preserve recordings and retry WAVs.
        // Quit/forget/pairing explicitly discard before reaching this cleanup.
        stopPtt(PttResult.LINK_LOST)
        linkJob?.cancelAndJoin()
        linkJob = null
        connection = null
        normalConnected = false
        app.status.linkConnected.value = false
        voiceLink.connection(false)
        updateVoiceLink()
    }
    private suspend fun restartLink(forceRefresh: Boolean = false) {
        followNotification()
        stopLink()
        val generation = ++linkGeneration
        linkJob = scope.launch { linkLoop(forceRefresh, generation) }
    }

    /**
     * v0.30: the only command this phone accepts is directtalk.set_mode with
     * an allowlisted mode string. It is queued, never applied inline; the
     * Activity switches at a safe moment. Everything else stays unsupported.
     * Diagnostics carry fixed labels only.
     */
    private fun handleInvoke(command: String, params: JsonObject): JsonObject =
        when (val parsed = ModeSwitchCommand.parse(command, params)) {
            is ModeSwitchCommand.Parsed.Rejected -> {
                app.status.event("ModeSwitch: rejected reason=${parsed.reason}")
                LinkResult.error(if (parsed.reason == "unsupported")
                    "unsupported: test device has no screen commands" else parsed.reason)
            }
            is ModeSwitchCommand.Parsed.Accepted -> {
                if (quitting || destroyed || stopping || !app.pairing.paired.value || app.status.pairingActive.value) {
                    app.status.event("ModeSwitch: rejected reason=unavailable")
                    LinkResult.error("unavailable")
                } else {
                    app.status.queueModeSwitch(parsed.target, android.os.SystemClock.elapsedRealtime())
                    app.status.event("ModeSwitch: queued target=${parsed.target}")
                    LinkResult.ok(buildJsonObject {
                        put("queued", JsonPrimitive(true))
                        put("mode", JsonPrimitive(if (parsed.target == UiMode.CALL) "call" else "ptt"))
                    })
                }
            }
        }

    private suspend fun linkLoop(forceRefresh: Boolean, generation: Long) {
        var refresh = forceRefresh
        try {
            while (currentCoroutineContext().isActive) {
                val record = app.pairing.load()
                if (record == null) {
                    app.status.identity.value = "未ペアリング"
                    app.status.link.value = "未ペアリング / 待機"
                    if (app.pairing.paired.value) delay(5_000) else app.pairing.paired.first { it }
                    continue
                }
                app.status.identity.value = "ペアリング情報: 保存済み"
                val profile = app.mode
                val current = GadgetConnection(record, OkHttpMuseHttp(), OkHttpSockets(), BuildConfig.VERSION_NAME,
                    onInvoke = { command, params -> handleInvoke(command, params) },
                    commands = RegistrationProfiles.commands(profile), guide = RegistrationProfiles.GUIDE,
                    forceRefresh = refresh,
                    displayName = "Direct Talk (${android.os.Build.MODEL})",
                    awaitMaintenance = { while (normalLinkMaintenanceBlocked(pttSession.snapshot.phase)) delay(100) },
                    awaitRefresh = { while (app.status.voiceActive.value || normalLinkMaintenanceBlocked(pttSession.snapshot.phase)) delay(100) },
                    onEvent = app.status::event,
                    onVmSelected = { _ -> app.status.identity.value = "ペアリング情報: 保存済み / VM選択済み" },
                    onRecordChanged = app.pairing::saveRefreshed,
                    onRefreshFailure = app.pairing::recordRefreshFailure,
                    onState = { state ->
                        val wasConnected = normalConnected
                        normalConnected = state == LinkState.Connected
                        if (wasConnected && !normalConnected && app.status.voiceActive.value)
                            app.status.event("Link: offline-during-call state=${state.javaClass.simpleName}")
                        if (!wasConnected && normalConnected && app.status.voiceActive.value)
                            app.status.event("Link: reconnected-during-call")
                        app.status.linkConnected.value = normalConnected
                        voiceLink.connection(normalConnected)
                        updateVoiceLink()
                        app.status.link.value = when (state) {
                            LinkState.CheckingVm -> "/fetch_vms 確認中"
                            LinkState.RefreshingToken -> "Refresh中"
                            is LinkState.Connecting -> "Noise XX / link.register中 ($profile)"
                            LinkState.Connected -> "接続済み ($profile)"
                            is LinkState.Retrying -> "再試行待機 ${state.delayMs / 1000}s: ${state.reason} ($profile)"
                        }
                        when (state) {
                            LinkState.Connected -> app.status.event("link.register: PASS ($profile)")
                            is LinkState.Retrying -> app.status.event("接続再試行待機: ${state.delayMs / 1000}s: ${state.reason} ($profile)")
                            else -> Unit
                        }
                    })
                refresh = false
                connection = current
                val end = try { current.run() } finally { connection = null }
                if (quitting || destroyed || stopping || generation != linkGeneration ||
                    !currentCoroutineContext().isActive) return
                speechHandoff.clear(); pttSession.discard(); pttRecorder?.unblock(); pttProbe?.cancel(); publishPtt()
                val expiredStatus = when (end) {
                    LinkEnd.PAIR_AGAIN -> 401
                    LinkEnd.UNPAIRED -> 0
                }
                // Persist expiry even for a server unpair, before removing the encrypted record.
                if (!app.pairing.recordRefreshFailure(gg.neighbor.musedive.core.pairing.RefreshCategory.EXPIRED, expiredStatus))
                    throw java.io.IOException("pairing_history_failed")
                app.pairing.clear(gg.neighbor.musedive.core.pairing.PairingClearReason.EXPIRED)
                app.status.identity.value = "未ペアリング"
                app.status.link.value = "ペアリング失効 / 自動破棄"
                app.status.event("Unpaired: PASS (record cleared; $end)")
                if (!quitting && !destroyed && !stopping && generation == linkGeneration) getSystemService(NotificationManager::class.java)
                    .notify(Notifications.ID_PAIR_AGAIN, Notifications.pairAgain(this@MuseLinkService))
                actions.trySend {
                    // A pairing started after expiry queued this must not be killed by it.
                    if (!quitting && !destroyed && peripheral == null && generation == linkGeneration) {
                        stopPairing(); shutdown(preserveLink = true)
                    }
                }
                return
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            app.status.event("接続停止: 通信またはKeystoreエラー（再接続してください）")
            app.status.link.value = "接続エラー / 再接続可能"
        } finally {
            normalConnected = false
            app.status.linkConnected.value = false
            voiceLink.connection(false)
            updateVoiceLink()
        }
    }

    private suspend fun shutdown(preserveLink: Boolean = false) {
        quitting = true
        stopPtt()
        stopVoice(immediate = true)
        app.draftToken = ""
        app.pendingToken = ""
        app.waitingForPermission = false
        stopPairing(preserveState = true)
        stopLink()
        if (!preserveLink) app.status.link.value = "停止"
        notificationJob?.cancelAndJoin()
        stopForeground(STOP_FOREGROUND_REMOVE)
        synchronized(notificationLock) { promotedTypes = null }
        stopSelf()
    }
    override fun onDestroy() {
        destroyed = true; pttReplyNotice = null; lastNotification = null
        PttThinkingTone.stop()
        pttExpiry.cancel()
        speechHandoff.clear(); speech.shutdown()
        runCatching { unregisterReceiver(controlReceiver) }
        pttSession.discard(); pttRecorder?.unblock()
        publishPtt()
        pttSnapshots.destroy()
        peripheral?.stop()
        peripheral = null
        pttProbe?.cancel()
        voiceProbe?.close()
        releaseCallWake()
        connection?.session?.close()
        scope.cancel()
        actions.close()
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        app.status.running.value = false
        app.status.pairingActive.value = false
        app.draftToken = ""
        app.pendingToken = ""
        instance = null
        super.onDestroy()
    }

    companion object {
        const val START = "direct.START"
        const val PAIR = "direct.PAIR"
        const val STOP_PAIR = "direct.STOP_PAIR"
        const val FORGET = "direct.FORGET"
        const val RECONNECT = "direct.RECONNECT"
        const val REFRESH = "direct.REFRESH"
        const val QUIT = "direct.QUIT"
        const val VOICE_TEST = "direct.VOICE_TEST"
        const val PTT_PROBE = "direct.PTT_PROBE"
        const val PTT_SPEAK_STOP = "direct.PTT_SPEAK_STOP"
        const val PTT_STOP = "direct.PTT_STOP"
        const val PTT_RETRY = "direct.PTT_RETRY"
        const val PTT_DISCARD = "direct.PTT_DISCARD"
        // v0.27より設定遷移時の録音破棄に使う既存の破棄経路
        const val PTT_PROBE_CANCEL = "direct.PTT_PROBE_CANCEL"
        const val VOICE_STOP = "direct.VOICE_STOP"
        const val VOICE_MUTE = "direct.VOICE_MUTE"
        const val VOICE_EXTEND = "direct.VOICE_EXTEND"
        const val VOICE_INTERRUPT = "direct.VOICE_INTERRUPT"
        @Volatile var instance: MuseLinkService? = null
            private set
        fun retainMicForModeSwitch() { instance?.retainMicForModeSwitchInternal() }
        fun releaseMicRetention() { instance?.let { it.actions.trySend { it.releaseMicRetentionInternal("mode-switch-done") } } }
        fun start(context: Context, action: String = START, pttSessionId: Long = -1, automaticPtt: Boolean = false, modeSwitch: Boolean = false, assistTrigger: Boolean = false): Boolean {
            if (action == VOICE_EXTEND) { instance?.extendVoiceControl(); return true }
            if (action == PTT_SPEAK_STOP) { instance?.stopSpeechControl(); return true }
            val alive = instance
            return dispatchServiceControl(action == PTT_DISCARD, alive != null,
                control = { alive?.discardPttControl(pttSessionId) },
                start = { runCatching { context.startForegroundService(Intent(context, MuseLinkService::class.java)
                    .setAction(action).putExtra("pttSession", pttSessionId).putExtra("automaticPtt", automaticPtt).putExtra("modeSwitch", modeSwitch).putExtra("assistTrigger", assistTrigger)) }.isSuccess })
        }
        // A dynamic non-exported receiver exists only while this Service is alive. A stale
        // notification stop action cannot instantiate a Service or reconnect the normal link.
        fun pendingPttSpeakStop(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 4,
            Intent(PTT_SPEAK_STOP).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun pendingVoiceExtend(context: Context): PendingIntent = PendingIntent.getBroadcast(context, 5,
            Intent(VOICE_EXTEND).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun refreshTtsAvailability() { instance?.refreshTtsControl() }
        fun quit(context: Context) { start(context, QUIT) }
        fun pendingVoiceMute(context: Context): PendingIntent = PendingIntent.getService(context, 3,
            Intent(context, MuseLinkService::class.java).setAction(VOICE_MUTE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun pendingVoiceStop(context: Context): PendingIntent = PendingIntent.getService(context, 2,
            Intent(context, MuseLinkService::class.java).setAction(VOICE_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun pendingQuit(context: Context): PendingIntent = PendingIntent.getService(context, 1,
            Intent(context, MuseLinkService::class.java).setAction(QUIT), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
