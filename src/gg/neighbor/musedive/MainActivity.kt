// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.Manifest
import android.app.AlertDialog
import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import gg.neighbor.musedive.core.link.RegistrationProfiles
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.core.tts.*
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.pairing.BlePairingPeripheral
import gg.neighbor.musedive.views.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow

/** One Activity. Secrets stay only in process memory, never saved view state. */
class MainActivity : Activity() {
    private enum class Screen { MAIN, SETTINGS, DEVELOPER, ONBOARDING, EXPIRED_GUIDE }
    private val app by lazy { museDive }
    private val handler = Handler(Looper.getMainLooper())
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var screen = Screen.MAIN
    private var step = 1
    private var mode = UiMode.CALL
    private var rePair = false
    private var pairAttempt = false
    private var nameConfirmed = false
    private var requested = 0
    private var started = false
    private var expanded = false
    private var notificationAction = MuseLinkService.START
    private var auto = AutoCallController()
    private var modeSwitchEndCallSentFor = -1L
    private var modeSwitchWaitLoggedFor = -1L
    private var lastAutoLinkAttemptMs = 0L
    private var resumed = false
    private var assistSession = false
    private var assistWakeRequested = false
    private var screenDeferredForUnlock = false
    private var settingsDismissPending = false
    private var settingsRequestId = 0L
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT && !isDestroyed) clearAssistLockSession()
        }
    }
    private var autoPtt = AutoPttObserver()
    private val deferredClose = DeferredAutoClose()
    private var retryingAuto = false
    private var pairingRecords: TextView? = null
    private lateinit var root: FrameLayout
    private lateinit var main: LinearLayout
    private lateinit var capsule: StateCapsule
    private lateinit var settings: Button
    private lateinit var meta: TextView
    private lateinit var modeRow: LinearLayout
    private lateinit var ptt: Button
    private lateinit var call: Button
    private lateinit var autoSwitch: Switch
    private lateinit var autoLabel: TextView
    private lateinit var autoInfo: Button
    private lateinit var autoCard: LinearLayout
    private var autoPopup: PopupWindow? = null
    private var currentAutoHint: String = ""
    private lateinit var orb: OrbRingView
    private lateinit var aux: TextView
    private lateinit var pttDiscard: Button
    private lateinit var pttControls: LinearLayout
    private lateinit var extend: Button
    private lateinit var end: EndCallButton
    private lateinit var diagnostic: TextView
    private lateinit var diagnosticPrevious: TextView
    private lateinit var diagnosticMore: Button
    private var previousUi: UiState? = null
    private var builtTier = -1
    private var rebuildingLayout = false
    private var token: EditText? = null
    private var tokenChecks: TextView? = null
    private var pairButton: Button? = null
    private var pairCancel: Button? = null
    private var wizardState: TextView? = null
    private var next: Button? = null
    private var currentName: TextView? = null
    private var permissionButtons = listOf<Button>()
    private var logView: TextView? = null
    private var ttsGuide: TextView? = null
    private var ttsInstall: Button? = null
    private var settingsAuto: Switch? = null
    private var settingsControls = mutableListOf<View>()
    // v0.38 voice-command setup section (onboarding step 2 / settings).
    private var voiceSetupStatus: TextView? = null
    private var voiceSetupDetail: Button? = null
    private var voiceSetupChooser: Button? = null
    private var voiceSetupRole: Button? = null
    private var voiceSetupOtherPackage: String? = null
    private var voiceSetupLoggedState: String? = null
    private var voiceSetupMessage: String? = null
    private var voiceSetupRoleRequestedAtMs = 0L
    private val graceStart = Runnable {
        if ((!started || !resumed) && !auto.modeSwitchOrigin && !auto.assistOrigin) {
            // Trigger arrived while the activity was stopped/paused (cover
            // closed, screen off): keep the launch intent and restart the
            // grace on resume instead of silently dropping it (v0.29).
            auto.deferGrace(SystemClock.elapsedRealtime())
            app.status.event("Auto: grace deferred until resume started=$started resumed=$resumed")
            render()
        } else if (run {
            val origin = auto.modeSwitchOrigin
            val assist = auto.assistOrigin
            val taken = auto.takeStart(conditions(), SystemClock.elapsedRealtime())
            if (taken) {
                val ok = if (mode == UiMode.CALL) beginVoice(assist = assist)
                    else beginAutomaticPtt(modeSwitch = origin, assist = assist)
                if (!ok) auto.startFailed()
                app.status.event("Auto: start mode=$mode started=$ok screen=${modeSwitchScreenLabel(resumed)} gate=${when { origin -> "explicit-command"; assist -> "assist-trigger"; else -> "auto-start" }}")
            }
            taken
        }) {
            // start handled above; origin must be read before takeStart clears it
        } else {
            // Blocked at fire time: controller keeps transient blocks as pending.
            app.status.event("Auto: grace expired without start started=$started reason=${auto.lastReason} pending=${auto.pending}")
            if (auto.pending) scheduleDeferredCloseCheck()
        }
        render()
    }
    /** v0.32: while a close is deferred for a queued trigger / mode switch,
     *  re-check once a second so queue expiry or drop still closes, and a
     *  pending trigger whose block cleared starts without waiting for an
     *  unrelated voice event or resume. */
    private val deferredCloseCheck = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            retryAuto(); render()
            if (deferredClose.sessionId != null || auto.pending ||
                app.status.pendingModeSwitch.value != null)
                handler.postDelayed(this, 1000)
        }
    }
    private fun scheduleDeferredCloseCheck() {
        handler.removeCallbacks(deferredCloseCheck)
        handler.postDelayed(deferredCloseCheck, 1000)
    }
    private fun dp(n: Int) = UiTokens.dp(this, n)
    // Reserve two text lines at the current font scale, even for a one-line state.
    // Fixed parents keep the orb/end coordinates stable when labels wrap.
    private fun twoLineSlot(sp: Int, paddingDp: Int, minimumDp: Int) =
        twoLineSlotHeight(sp, dp(paddingDp), dp(minimumDp), resources.displayMetrics.scaledDensity)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = savedInstanceState?.getString("screen")?.let { runCatching { Screen.valueOf(it) }.getOrNull() }
            ?: when {
                app.pairing.paired.value -> Screen.MAIN
                app.status.pairingActive.value -> Screen.ONBOARDING
                shouldShowExpiredGuide(app.pairing.paired.value, app.pairing.metadata.value) -> Screen.EXPIRED_GUIDE
                else -> Screen.ONBOARDING
            }
        notificationAction = savedInstanceState?.getString("notificationAction") ?: MuseLinkService.START
        step = savedInstanceState?.getInt("step", 1) ?: 1
        rePair = savedInstanceState?.getBoolean("rePair") ?: false
        pairAttempt = savedInstanceState?.getBoolean("pairAttempt") ?: false
        nameConfirmed = savedInstanceState?.getBoolean("nameConfirmed") ?: false
        requested = savedInstanceState?.getInt("requested") ?: 0
        // v0.34: a retained COMPLETED result must not leak the temporary
        // mode into a fresh launch; default is lastMode (see LaunchMode).
        run {
            val restored = savedInstanceState?.getString("mode")?.let { runCatching { UiMode.valueOf(it) }.getOrNull() }
            val decision = decideLaunchMode(savedInstanceState == null, false, launchKind(intent),
                restored ?: app.ui.lastMode, restored, app.ui.lastMode,
                app.status.pttProbe.value, app.status.voiceActive.value, false)
            mode = decision.mode
            if (decision.clearCompletedPtt) app.status.clearPttResult()
            app.status.event("LaunchMode: mode=$mode reason=${decision.reason} kind=${launchKind(intent)} fresh=${savedInstanceState == null} phase=${app.status.pttProbe.value.phase}")
        }
        autoPtt = AutoPttObserver(savedInstanceState?.getLong("autoCloseSessionId", 0L)?.takeIf { it > 0 },
            savedInstanceState?.getBoolean("awaitingAutoPtt") ?: false,
            savedInstanceState?.getLong("autoPttBaseline") ?: 0L,
            savedInstanceState?.getLong("autoPttRejectionBaseline") ?: 0L)
        auto = AutoCallController(savedInstanceState?.getBoolean("autoStartConsumed") ?: false,
            savedInstanceState?.getBoolean("autoOrigin") ?: false, savedInstanceState?.getBoolean("hadReady") ?: false,
            savedInstanceState?.getString("previousPhase")?.let { VoicePhase.valueOf(it) } ?: VoicePhase.IDLE,
            savedInstanceState?.getBoolean("finishConsumed") ?: false)
        assistSession = savedInstanceState?.getBoolean("assistSession") ?: (launchKind(intent) == "assist")
        assistWakeRequested = savedInstanceState == null && launchKind(intent) == "assist"
        root = FrameLayout(this)
        setContentView(root)
        val unlockFilter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unlockReceiver, unlockFilter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(unlockReceiver, unlockFilter)
        root.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        root.requestApplyInsets()
        // Cover-screen windows can resize without an activity recreation
        // (MultiStar ratio / letterbox). Rebuild the main layout when the
        // actual window height crosses a tier boundary.
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (screen == Screen.MAIN && !rebuildingLayout && builtTier >= 0 &&
                currentLayoutTier() != builtTier) {
                rebuildingLayout = true
                handler.post { rebuildingLayout = false; if (screen == Screen.MAIN) showScreen() }
            }
        }
        selectExpiredGuide()
        showScreen()
        fun watch(flow: StateFlow<*>) { uiScope.launch { flow.collect { handler.post { if (!isDestroyed) render() } } } }
        uiScope.launch { app.status.voiceSnapshotEvents.collect { snapshot -> handler.post {
            if (!isDestroyed) {
                if (auto.observe(snapshot, app.ui.autoCallAndClose && pttAllowsAutomaticCall(mode, app.status.pttProbe.value), screen == Screen.MAIN, hasPendingRedial = auto.pending || app.status.pendingModeSwitch.value != null)) {
                    app.status.event("Auto: finish-after-call")
                    finish()
                } else { render(); retryAuto() }
            }
        } } }
        listOf(app.status.voiceActive, app.status.voiceAudioClosed, app.status.pttProbe, app.status.automaticPttRejections,
            app.status.logs, app.status.tts, app.status.linkConnected, app.status.pairing, app.status.pairingActive,
            app.status.pendingModeSwitch,
            app.pairing.paired, app.pairing.problem, app.pairing.metadata).forEach(::watch)
        considerAuto(savedInstanceState == null, false, intent)
        autoConnectNormal(savedInstanceState != null, launchKind(intent) in listOf("launcher", "main", "assist", "history"))
    }
    private fun label(value: String, size: Float = 15f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(UiTokens.ink)
        setPadding(0, dp(8), 0, dp(8)); fontFeatureSettings = "tnum"
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; textSize = 14f; minHeight = dp(48)
        setTextColor(UiTokens.white); background = UiTokens.pill(this@MainActivity, UiTokens.ink)
        setPadding(dp(16), dp(8), dp(16), dp(8)); setOnClickListener { action() }
    }
    /** Settings-style back link: cobalt text with ripple, not a filled pill. */
    private fun textLink(value: String, action: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; textSize = 15f; minHeight = dp(48)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(0, 0, dp(16), 0); setTextColor(UiTokens.cobalt)
        val ripple = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        setBackgroundResource(ripple.resourceId)
        setOnClickListener { action() }
    }
    /** Light card separating onboarding sections visually. */
    private fun card(): LinearLayout = column().apply {
        background = UiTokens.pill(this@MainActivity, UiTokens.white, UiTokens.border, 16)
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }
    private fun LinearLayout.item(view: View, height: Int = -2, bottomMarginDp: Int = 8) {
        addView(view, LinearLayout.LayoutParams(-1, height).apply { bottomMargin = dp(bottomMarginDp) })
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    /** FLAG_SECURE only on the token-input step; elsewhere screenshots stay
     *  available so setup can be navigated by sending screenshots to Muse. */
    private fun applySecureFlag() {
        if (SecureScreen.required(screen == Screen.ONBOARDING, step)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    private fun showScreen() {
        autoPopup?.dismiss(); autoPopup = null
        if (screen != Screen.MAIN) { assistSession = false; assistWakeRequested = false }
        applyAssistLockPolicy()
        applySecureFlag()
        orbIfPresent(false)
        token = null; tokenChecks = null; pairButton = null; pairCancel = null; wizardState = null
        next = null; currentName = null; permissionButtons = emptyList(); logView = null; settingsAuto = null
        voiceSetupStatus = null; voiceSetupDetail = null; voiceSetupChooser = null; voiceSetupRole = null
        voiceSetupOtherPackage = null; voiceSetupLoggedState = null; voiceSetupMessage = null
        settingsControls.clear(); previousUi = null
        root.removeAllViews()
        // Restored settings/onboarding must stay unbuilt behind the keyguard.
        screenDeferredForUnlock = screen != Screen.MAIN && keyguard.isKeyguardLocked
        if (screenDeferredForUnlock) return
        when (screen) { Screen.MAIN -> buildMain(); Screen.SETTINGS -> buildSettings(); Screen.DEVELOPER -> buildDeveloper(); Screen.ONBOARDING -> buildOnboarding(); Screen.EXPIRED_GUIDE -> buildExpiredGuide() }
        render()
    }
    @Suppress("DEPRECATION")
    private fun applyAssistLockPolicy() {
        val policy = assistLockPolicy(assistSession, screen == Screen.MAIN, app.pairing.paired.value, assistWakeRequested)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(policy.showWhenLocked)
            setTurnScreenOn(policy.turnScreenOn)
        } else {
            if (policy.showWhenLocked) window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            if (policy.turnScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }
    private fun clearAssistLockSession() {
        assistSession = false; assistWakeRequested = false
        applyAssistLockPolicy()
        if (screenDeferredForUnlock && !keyguard.isKeyguardLocked) showScreen()
    }
    private fun windowHeightDp(): Int {
        val density = resources.displayMetrics.density
        return if (density > 0f && root.height > 0) (root.height / density).toInt() else 0
    }
    private fun currentLayoutTier() =
        mainLayoutTier(windowHeightDp(), resources.configuration.screenHeightDp)
    private fun buildMain() {
        val tier = currentLayoutTier(); builtTier = tier
        val compact = tier >= 1
        val short = tier == 2
        val rowMarginDp = when {
            short -> CompactMainLayout.SHORT_ROW_MARGIN_DP
            compact -> CompactMainLayout.ROW_MARGIN_DP
            else -> 8
        }
        val headerHeightDp = if (short) CompactMainLayout.SHORT_HEADER_HEIGHT_DP
            else CompactMainLayout.HEADER_HEIGHT_DP
        main = column().apply {
            if (compact) {
                val vertical = if (short) CompactMainLayout.SHORT_VERTICAL_PADDING_DP
                    else CompactMainLayout.VERTICAL_PADDING_DP
                setPadding(dp(CompactMainLayout.HORIZONTAL_PADDING_DP), dp(vertical),
                    dp(CompactMainLayout.HORIZONTAL_PADDING_DP), dp(vertical))
            } else setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        // Weight fills ordinary screens; overflow can scroll at extreme font/window sizes.
        val viewport = ScrollView(this).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER }
        viewport.addView(main, FrameLayout.LayoutParams(-1, -1))
        root.addView(viewport, FrameLayout.LayoutParams(-1, -1))
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        capsule = StateCapsule(this, compact)
        header.addView(capsule, LinearLayout.LayoutParams(0, if (compact) -1 else -2, 1f).apply { marginEnd = dp(8) })
        settings = button("設定") { openSettings() }.apply {
            if (compact) {
                setPadding(dp(6), dp(4), dp(6), dp(4))
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; contentDescription = text
                setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
        }
        header.addView(settings, LinearLayout.LayoutParams(dp(if (compact) 64 else 72), if (compact) dp(headerHeightDp) else -2))
        main.item(header, if (compact) dp(headerHeightDp) else twoLineSlot(13, 16, 56), rowMarginDp)
        val topSlot = FrameLayout(this)
        meta = label("", 13f).apply { gravity = Gravity.CENTER; maxLines = 2 }
        topSlot.addView(meta, FrameLayout.LayoutParams(-1, -1))
        modeRow = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4)); background = UiTokens.pill(this@MainActivity, UiTokens.track) }
        ptt = button("PTTモード") { changeMode(UiMode.PTT) }
        call = button("通話モード") { changeMode(UiMode.CALL) }
        listOf(call, ptt).forEach {
            it.maxLines = 1; it.contentDescription = it.text
            it.setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        modeRow.addView(call, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(4) })
        modeRow.addView(ptt, LinearLayout.LayoutParams(0, -1, 1f))
        topSlot.addView(modeRow, FrameLayout.LayoutParams(-1, -1))
        main.item(topSlot, dp(when {
            short -> CompactMainLayout.SHORT_MODE_HEIGHT_DP
            compact -> CompactMainLayout.MODE_HEIGHT_DP
            else -> 48
        }), rowMarginDp)
        autoCard = LinearLayout(this).apply {
            val verticalPadding = if (compact) dp(CompactMainLayout.AUTO_VERTICAL_PADDING_DP) else dp(4)
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), verticalPadding, dp(8), verticalPadding)
        }
        autoLabel = label("自動開始・自動終了", 14f).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, 0)
            if (compact) {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; contentDescription = text
                setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
        }
        autoInfo = Button(this).apply {
            text = "i"; isAllCaps = false; textSize = 13f
            minWidth = 0; minHeight = 0; setPadding(0, 0, 0, 0)
            contentDescription = "自動開始・自動終了の説明"
            setOnClickListener { showAutoInfo() }
        }
        autoSwitch = Switch(this).apply {
            contentDescription = "自動開始・自動終了"; minHeight = dp(if (compact) CompactMainLayout.SWITCH_HEIGHT_DP else 48)
            UiTokens.applySwitchStyle(this)
            isChecked = app.ui.autoCallAndClose
            setOnCheckedChangeListener { _, checked ->
                if (isEnabled && app.ui.autoCallAndClose != checked) {
                    app.ui.autoCallAndClose = checked
                    if (checked) {
                        val phase = app.status.voiceSnapshot.value.phase
                        val inCall = app.status.voiceActive.value || phase != VoicePhase.IDLE
                        // During a call toggleOn only records the preference:
                        // auto-close applies to this hangup, auto-start from
                        // the next launch, and no redial is pended (v0.13).
                        if (auto.toggleOn(conditions(), SystemClock.elapsedRealtime(), inCall)) {
                            handler.removeCallbacks(graceStart); handler.postDelayed(graceStart, 1500)
                            if (mode == UiMode.PTT) autoConnectNormal()
                        }
                        if (inCall) {
                            handler.removeCallbacks(graceStart)
                            app.status.event("Auto: switch-on-in-call phase=$phase -> ${auto.lastReason}")
                        } else {
                            app.status.event("Auto: switch-on ${autoDiag()} -> ${auto.lastReason}")
                        }
                    } else {
                        handler.removeCallbacks(graceStart); auto.cancelGrace("switch-off"); deferredClose.clear()
                        app.status.event("Auto: switch-off phase=${app.status.voiceSnapshot.value.phase} -> ${auto.lastReason}")
                    }
                    render()
                }
            }
        }
        autoCard.addView(autoLabel, LinearLayout.LayoutParams(0, if (compact) -1 else -2, 1f))
        autoCard.addView(autoInfo, LinearLayout.LayoutParams(dp(40), dp(40)))
        autoCard.addView(autoSwitch, LinearLayout.LayoutParams(-2, -2))
        main.item(autoCard, if (compact) dp(CompactMainLayout.AUTO_HEIGHT_DP) else -2, rowMarginDp)
        orb = OrbRingView(this, compact).apply { setOnClickListener {
            when {
                auto.gracePending -> cancelGrace()
                app.status.voiceActive.value -> action(MuseLinkService.VOICE_MUTE)
                mode == UiMode.PTT || app.status.pttProbe.value.active -> pttOrb()
                else -> beginVoice()
            }
        } }
        aux = label("", 13f).apply { setPadding(0, dp(2), 0, dp(2)); gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setOnClickListener { if (auto.gracePending) cancelGrace() } }
        pttControls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        pttDiscard = button("破棄する") { action(MuseLinkService.PTT_DISCARD) }
        pttControls.addView(pttDiscard, LinearLayout.LayoutParams(0, -1, 1f))
        extend = button("+30秒 延長する（待って）") { action(MuseLinkService.VOICE_EXTEND) }
        if (compact) {
            // No aux line on the cover screen; the extend button overlays the
            // orb area bottom so the end button never moves or clips.
            val orbSlot = FrameLayout(this)
            orbSlot.addView(orb, FrameLayout.LayoutParams(-1, -1))
            orbSlot.addView(extend, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM).apply {
                marginStart = dp(24); marginEnd = dp(24); bottomMargin = dp(4)
            })
            // Discard overlays the orb only while a retry is pending.
            orbSlot.addView(pttControls, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM).apply {
                marginStart = dp(24); marginEnd = dp(24); bottomMargin = dp(4)
            })
            main.addView(orbSlot, LinearLayout.LayoutParams(-1, 0, 1f).apply {
                bottomMargin = dp(CompactMainLayout.ORB_BOTTOM_MARGIN_DP)
            })
        } else {
            main.addView(orb, LinearLayout.LayoutParams(-1, 0, 1f))
            val operationSlot = FrameLayout(this)
            operationSlot.addView(extend, FrameLayout.LayoutParams(-1, -1))
            operationSlot.addView(pttControls, FrameLayout.LayoutParams(-1, -1))
            main.item(operationSlot, dp(48))
        }
        end = EndCallButton(this).apply { setOnClickListener {
            app.status.clearModeSwitch()
            when { auto.gracePending -> cancelGrace(); app.status.voiceActive.value -> action(MuseLinkService.VOICE_STOP); else -> { if (mode == UiMode.PTT || app.status.pttProbe.value.active) action(MuseLinkService.QUIT); finish() } }
        } }
        main.item(end, if (compact) dp(CompactMainLayout.END_HEIGHT_DP) else twoLineSlot(14, 24, 56), rowMarginDp)
        (end.layoutParams as LinearLayout.LayoutParams).apply { marginStart = dp(56); marginEnd = dp(56) }
        if (!compact) main.item(aux, twoLineSlot(13, 4, 48))
        // Reserve two lines and the detail link even when collapsed; expansion never shifts controls.
        val strip = FrameLayout(this)
        val diagnosticHeight = twoLineSlot(11, 8, 48)
        diagnostic = label("", 11f).apply {
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { expanded = !expanded; render() }
            contentDescription = "診断ステータス。タップで最新と直前を表示"
        }
        diagnosticPrevious = label("", 11f).apply {
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { expanded = !expanded; render() }
        }
        strip.addView(diagnostic, FrameLayout.LayoutParams(-1, diagnosticHeight / 2))
        strip.addView(diagnosticPrevious, FrameLayout.LayoutParams(-1, diagnosticHeight / 2).apply { topMargin = diagnosticHeight / 2 })
        diagnosticMore = button("診断ログを開く") { openSettings() }
        strip.addView(diagnosticMore, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM))
        if (!compact) main.addView(strip, LinearLayout.LayoutParams(-1, diagnosticHeight + dp(52)))
    }
    private fun scrollPage(title: String): LinearLayout {
        root.background = UiTokens.background(Surface.LIGHT)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = column().apply { setPadding(dp(24), dp(16), dp(24), dp(24)) }
        scroll.addView(body); root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        body.item(label(title, 25f))
        return body
    }
    private fun currentUiState() = UiState.derive(UiInput(app.pairing.paired.value, app.status.pairingActive.value,
        app.status.voiceActive.value, app.status.voiceSnapshot.value, mode, app.ui.autoCallAndClose,
        app.status.linkConnected.value, auto.gracePending, pttProbe = app.status.pttProbe.value,
        autoPending = auto.pending, nowMs = SystemClock.elapsedRealtime(), compact = builtTier >= 1))
    private fun openSettings() {
        if (screen != Screen.MAIN || isFinishing || isDestroyed) return
        val access = currentUiState().settingsAccess
        if (access == SettingsAccess.BLOCKED) return
        if (keyguard.isKeyguardLocked) {
            if (settingsDismissPending) return
            settingsDismissPending = true
            val requestId = ++settingsRequestId
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    if (requestId != settingsRequestId) return
                    settingsDismissPending = false
                    if (!keyguard.isKeyguardLocked) openSettings()
                }
                override fun onDismissCancelled() { if (requestId == settingsRequestId) settingsDismissPending = false }
                override fun onDismissError() { if (requestId == settingsRequestId) settingsDismissPending = false }
            })
            return
        }
        // Ending a call or discarding a recording is explicit, never a side
        // effect of a stray tap on a small header button.
        when (access) {
            SettingsAccess.END_CALL_AND_OPEN -> AlertDialog.Builder(this)
                .setMessage("通話を終了して設定を開きますか？")
                .setPositiveButton("終了して開く") { _, _ -> openSettingsAfterCancel(access) }
                .setNegativeButton("戻る", null).show()
            SettingsAccess.CANCEL_PTT_RECORDING_AND_OPEN -> AlertDialog.Builder(this)
                .setMessage("録音を破棄して設定を開きますか？")
                .setPositiveButton("破棄して開く") { _, _ -> openSettingsAfterCancel(access) }
                .setNegativeButton("戻る", null).show()
            else -> openSettingsAfterCancel(access)
        }
    }
    private fun openSettingsAfterCancel(access: SettingsAccess) {
        if (screen != Screen.MAIN || isFinishing || isDestroyed || keyguard.isKeyguardLocked) return
        // The confirmation dialog may have outlived the state it described.
        val latest = currentUiState().settingsAccess
        if (latest == SettingsAccess.BLOCKED) { toast("状態が変わったため、設定を開けませんでした"); render(); return }
        if (latest != access) { openSettings(); return }
        app.status.clearModeSwitch()
        if (access != SettingsAccess.OPEN) {
            handler.removeCallbacks(graceStart); auto.suppressAutoClose(); autoPtt.clear(); deferredClose.clear()
            app.status.event("Settings: cancel access=$access")
        }
        val dispatched = when (access) {
            SettingsAccess.END_CALL_AND_OPEN -> action(MuseLinkService.VOICE_STOP)
            SettingsAccess.CANCEL_PTT_RECORDING_AND_OPEN -> action(MuseLinkService.PTT_PROBE_CANCEL)
            else -> true
        }
        if (!dispatched) return
        autoConnectNormal(); MuseLinkService.refreshTtsAvailability(); screen = Screen.SETTINGS; showScreen()
    }
    private fun buildSettings() {
        root.background = UiTokens.background(Surface.LIGHT)
        val page = column()
        val back = Button(this).apply {
            text = "＜ メイン画面へ戻る"; isAllCaps = false; gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = dp(48); setPadding(dp(24), 0, dp(24), 0); setTextColor(UiTokens.cobalt)
            val ripple = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            setBackgroundResource(ripple.resourceId)
            setOnClickListener { screen = Screen.MAIN; showScreen() }
        }
        page.addView(back, LinearLayout.LayoutParams(-1, dp(48)))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = column().apply { setPadding(dp(24), dp(16), dp(24), dp(24)) }
        scroll.addView(body); page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        body.item(label("設定", 25f))
        fun control(view: View) { body.item(view); settingsControls.add(view) }
        settingsAuto = Switch(this).apply {
            text = "自動開始・自動終了"; minHeight = dp(48); isChecked = app.ui.autoCallAndClose
            UiTokens.applySwitchStyle(this)
            setOnCheckedChangeListener { _, checked -> if (isEnabled) { app.ui.autoCallAndClose = checked; render() } }
        }.also { control(it) }
        body.item(label("音声ルート・無言タイムアウト・効果音は次回通話から反映。全体上限は30分です。", 13f))
        fun choices(title: String, labels: List<String>, selected: Int, choose: (Int) -> Unit) {
            body.item(label(title, 18f))
            val group = RadioGroup(this)
            labels.forEachIndexed { index, value -> group.addView(RadioButton(this).apply {
                id = View.generateViewId(); text = value; minHeight = dp(48); isChecked = selected == index
                setOnClickListener { if (isEnabled) choose(index) }; settingsControls.add(this)
            }) }
            body.item(group)
        }
        body.item(label("PTTの読み上げはOSのメディア出力先に従います。本体設定でもBluetoothから再生される場合があります。", 13f))
        body.item(label("オフライン日本語音声を優先します。未導入時は端末既定のネットワーク音声が使われ、返信が外部の音声合成サービスへ送信される場合があります。", 13f))
        ttsGuide = label("日本語音声データが必要です。端末のTTS設定で日本語を導入してください。", 13f).also { body.item(it) }
        ttsInstall = button("音声データを入れる") { installTtsData() }.also { control(it) }
        choices("音声ルート", listOf("BT優先", "本体"), if (app.ui.voiceUseBluetooth) 0 else 1) { app.ui.voiceUseBluetooth = it == 0 }
        choices("無言タイムアウト", listOf("90秒", "180秒（既定）", "300秒"), listOf(90, 180, 300).indexOf(app.ui.idleSeconds)) { app.ui.idleSeconds = listOf(90, 180, 300)[it] }
        control(Switch(this).apply { text = "効果音（開始・終了）"; minHeight = dp(48); isChecked = app.ui.cueEnabled
            UiTokens.applySwitchStyle(this)
            setOnCheckedChangeListener { _, checked -> if (isEnabled) app.ui.cueEnabled = checked } })
        control(Switch(this).apply { text = "PTT返信待ちの思考音"; minHeight = dp(48); isChecked = app.ui.thinkingToneEnabled
            UiTokens.applySwitchStyle(this)
            setOnCheckedChangeListener { _, checked -> if (isEnabled) app.ui.thinkingToneEnabled = checked } })
        control(button("再ペアリング / 初期設定") {
            rePair = app.pairing.paired.value; pairAttempt = false; step = 1; nameConfirmed = false
            screen = Screen.ONBOARDING; showScreen()
        })
        body.item(button("アプリ詳細設定（権限の再許可）") { appDetails() })
        body.item(button("電池最適化の設定") { batterySettings() })
        addVoiceCommandSetup(body)
        pairingRecords = label("", 13f).also { body.item(it) }
        body.item(label("最終refresh結果が「失効」なら再ペアリングが必要です。「保持して再試行待ち」は保存情報を保持して再試行します。表示秒数は待機時間です。", 13f))
        body.item(label("診断ログ（直近100行・秘密値と本文なし）", 18f))
        body.item(button("診断ログをコピー") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Direct Talk diagnostics", app.status.logs.value.joinToString("\n")))
            toast("診断ログをコピーしました")
        })
        logView = label("", 12f).apply { setTextIsSelectable(true) }.also { body.item(it) }
        body.item(button("開発者向け") { screen = Screen.DEVELOPER; showScreen() })
    }
    private fun buildExpiredGuide() {
        val body = scrollPage("再ペアリングが必要です")
        body.item(label("ペアリングが失効したか、サーバー側で解除された可能性があります。失効・別端末での置換・使用済み・解除のどれかは、この端末では区別できません。"))
        body.item(label("別端末のClaudeアプリでDeveloper modeを開き、Allow community devicesを有効にしてください。この端末の初期設定で権限・Bluetooth・端末名を確認し、SDKトークンを入力して再登録します。"))
        body.item(button("再ペアリングをはじめる") {
            rePair = false; pairAttempt = false; step = 1; nameConfirmed = false
            screen = Screen.ONBOARDING; showScreen()
        })
    }
    private fun selectExpiredGuide(): Boolean {
        if (screen == Screen.EXPIRED_GUIDE || !shouldEnterExpiredGuide(app.pairing.paired.value,
                app.pairing.metadata.value, screen == Screen.ONBOARDING, app.status.pairingActive.value)) return false
        screen = Screen.EXPIRED_GUIDE
        return true
    }
    private fun buildDeveloper() {
        val body = scrollPage("開発者向け")
        body.item(textLink("＜ 設定へ戻る") { screen = Screen.SETTINGS; showScreen() })
        fun control(view: View) { body.item(view); settingsControls.add(view) }
        fun choices(title: String, labels: List<String>, selected: Int, choose: (Int) -> Unit) {
            body.item(label(title, 18f))
            val group = RadioGroup(this)
            labels.forEachIndexed { index, value -> group.addView(RadioButton(this).apply {
                id = View.generateViewId(); text = value; minHeight = dp(48); isChecked = selected == index
                setOnClickListener { if (isEnabled) choose(index) }; settingsControls.add(this)
            }) }
            body.item(group)
        }
        body.item(label("広告形式の比較。通常の初期設定はOFFICIALを使用。MACは旧試験形式で、MG-は通常の命名には使いません。", 13f))
        choices("広告形式（次回待ち受け）", BlePairingPeripheral.AdvForm.entries.map { it.name }, BlePairingPeripheral.AdvForm.entries.indexOf(app.advForm)) { app.advForm = BlePairingPeripheral.AdvForm.entries[it] }
        choices("commands（次回通常link）", listOf("guideのみ", "フル（登録比較用）", "空（切り分け用）"), RegistrationProfiles.Mode.entries.indexOf(app.mode)) { app.mode = RegistrationProfiles.Mode.entries[it] }
        control(button("通常link 接続開始") { beginLink(MuseLinkService.START) })
        control(button("通常link 再接続") { beginLink(MuseLinkService.RECONNECT) })
        control(button("強制refreshして再接続") { beginLink(MuseLinkService.REFRESH) })
        control(button("接続停止 / Quit") { action(MuseLinkService.QUIT) })
        control(button("ペアリングを忘れる（ローカル）") { action(MuseLinkService.FORGET) })
        control(button("応答を割り込む（通話時の試験操作）") { action(MuseLinkService.VOICE_INTERRUPT) })
        control(button("入力を消す") { app.draftToken = ""; app.pendingToken = "" })
        body.item(label("Direct Talk for Muse v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 12f))
        body.item(label("Direct Talk for Museは非公式アプリであり、Metaとの提携やMetaによる承認・推奨を受けたものではありません。MuseはMetaの商標です。", 12f))
    }
    /**
     * v0.38: earbud/glasses voice-command setup guidance, shared by the
     * onboarding permission step and settings. Skippable; never gates the
     * wizard. Detection and fixed-label diagnostics live in
     * refreshVoiceSetup(); app labels are shown on screen only.
     */
    private fun addVoiceCommandSetup(body: LinearLayout) {
        val section = card()
        section.item(label("イヤホン等から起動できるようにする", 18f), bottomMarginDp = 0)
        section.item(label("イヤホン等のボイスコマンド呼び出しは、デフォルトアシスタント設定とは別の関連付けで決まります。他のアプリに固定されていると、Direct Talkが起動しません。あとで設定画面からも直せるので、ここはスキップしても大丈夫です。", 13f))
        voiceSetupStatus = label("", 14f).also { section.item(it) }
        voiceSetupDetail = button("関連付け先アプリの設定を開く") {
            voiceSetupOtherPackage?.let { pkg ->
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                }.onFailure { toast("端末の設定アプリから開いてください") }
            }
        }.also { section.item(it) }
        voiceSetupChooser = button("選択画面を開いてDirect Talkを選ぶ") {
            runCatching { startActivity(Intent(Intent.ACTION_VOICE_COMMAND)) }
                .onFailure { toast("選択画面を開けませんでした") }
        }.also { section.item(it) }
        voiceSetupRole = button("デフォルトアシスタントに設定する") { requestAssistantRole() }.also { section.item(it) }
        body.item(section, bottomMarginDp = 16)
        refreshVoiceSetup()
    }
    private fun requestAssistantRole() {
        voiceSetupMessage = null
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                !roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                voiceSetupRoleRequestedAtMs = SystemClock.elapsedRealtime()
                val launched = runCatching {
                    startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), 220)
                }.isSuccess
                app.status.event("VoiceSetup: role-request route=request-role result=" +
                    if (launched) "launched" else "launch-failed")
                if (!launched) assistantRoleSettingsFallback("launch-failed")
                return
            }
            if (roles?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true) { refreshVoiceSetup(); return }
        }
        app.status.event("VoiceSetup: role-request route=settings-fallback result=launched")
        assistantRoleSettingsFallback("settings-fallback")
    }
    /** Fixed on-screen wording + default-apps settings; never exception text. */
    private fun assistantRoleSettingsFallback(reason: String) {
        voiceSetupMessage = "この端末では選択画面を開けませんでした。開いた設定で「デジタルアシストアプリ」からDirect Talkを選んでください。"
        app.status.event("VoiceSetup: role-request fallback reason=$reason")
        refreshVoiceSetup()
        if (!openSystem(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            voiceSetupMessage = "この端末では選択画面を開けませんでした。端末の設定→アプリ→デフォルトアプリ→デジタルアシストアプリからDirect Talkを選んでください。"
            refreshVoiceSetup()
        }
    }
    private fun refreshVoiceSetup() {
        val status = voiceSetupStatus ?: return
        val resolved = runCatching {
            packageManager.resolveActivity(Intent(Intent.ACTION_VOICE_COMMAND),
                PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        val target = classifyVoiceCommandTarget(resolved, packageName)
        voiceSetupOtherPackage = if (target == VoiceCommandTarget.OTHER) resolved else null
        val otherLabel = voiceSetupOtherPackage?.let { pkg ->
            runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
                .getOrNull()?.takeIf { it.isNotBlank() }
        } ?: "他のアプリ"
        val route = if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            assistantRoleRoute(Build.VERSION.SDK_INT,
                roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true,
                roles?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true)
        } else assistantRoleRoute(Build.VERSION.SDK_INT, roleAvailable = false, roleHeld = false)
        val state = "target=${voiceCommandTargetLabel(target)} role=${assistantRoleLabel(route)}"
        if (voiceSetupLoggedState != state) {
            voiceSetupLoggedState = state
            app.status.event("VoiceSetup: $state")
        }
        val targetText = when (target) {
            VoiceCommandTarget.SELF -> "ボイスコマンドの関連付け：Direct Talk（設定済み）"
            VoiceCommandTarget.OTHER -> "ボイスコマンドの関連付け：${otherLabel}に固定されています。\n解除するには、下のボタンで${otherLabel}の設定を開き、「デフォルトで開く」→「消去」を選んでください。戻ってきたら選択画面を開けます。"
            VoiceCommandTarget.UNSELECTED -> "ボイスコマンドの関連付け：未選択です。下のボタンで選択画面を開き、Direct Talkを「常に」選んでください。"
        }
        val roleText = when (route) {
            AssistantRoleRoute.HELD -> "デフォルトアシスタント：Direct Talk（設定済み）"
            AssistantRoleRoute.REQUEST_ROLE -> "デフォルトアシスタント：未設定（任意）"
            AssistantRoleRoute.SETTINGS_FALLBACK -> "デフォルトアシスタント：設定画面で選べます（任意）"
            AssistantRoleRoute.UNAVAILABLE -> "デフォルトアシスタント：この端末では設定できません"
        }
        if (route == AssistantRoleRoute.HELD) voiceSetupMessage = null
        val text = "$targetText\n$roleText" + (voiceSetupMessage?.let { "\n$it" } ?: "")
        if (status.text.toString() != text) status.text = text
        voiceSetupDetail?.visibility = if (target == VoiceCommandTarget.OTHER) View.VISIBLE else View.GONE
        voiceSetupChooser?.visibility = if (target == VoiceCommandTarget.UNSELECTED) View.VISIBLE else View.GONE
        voiceSetupRole?.visibility = if (route == AssistantRoleRoute.HELD ||
            route == AssistantRoleRoute.UNAVAILABLE) View.GONE else View.VISIBLE
    }
    private fun buildOnboarding() {
        val titles = listOf("はじめに", "4つの権限を許可", "この端末の名前を変更", "別端末のMuseで登録", "ペアリング完了")
        val body = scrollPage("Step $step / 5\n${titles[step - 1]}")
        val progress = LinearLayout(this).apply { gravity = Gravity.CENTER }
        repeat(5) { index ->
            progress.addView(View(this).apply {
                background = UiTokens.pill(this@MainActivity, if (index < step) UiTokens.ink else UiTokens.track)
            }, LinearLayout.LayoutParams(0, dp(4), 1f).apply { if (index < 4) marginEnd = dp(6) })
        }
        body.item(progress, dp(12), 12)
        if (step > 1 || rePair) body.item(textLink(when { app.status.pairingActive.value -> "＜ 待ち受けを停止して戻る"; step > 1 -> "＜ 前へ"; else -> "＜ 設定へ戻る" }) { wizardBack() })
        when (step) {
            1 -> {
                val hero = column().apply {
                    background = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                        intArrayOf(UiTokens.accentColor, UiTokens.ink)).apply { cornerRadius = dp(20).toFloat() }
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                }
                listOf("イヤホンから、", "そのまま話しかける。").forEach { line ->
                    hero.item(TextView(this).apply {
                        text = line; maxLines = 1
                        setAutoSizeTextTypeUniformWithConfiguration(20, 30, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        setTextColor(UiTokens.white); includeFontPadding = true
                        setLineSpacing(0f, 1.3f); minHeight = dp(44)
                    }, bottomMarginDp = 0)
                }
                body.item(hero, bottomMarginDp = 16)
                body.item(label("Direct Talk for Museは非公式アプリであり、Metaとの提携やMetaによる承認・推奨を受けたものではありません。MuseはMetaの商標です。", 13f))
                val prepare = card()
                prepare.item(label("用意するもの", 20f), bottomMarginDp = 0)
                prepare.item(label("1. Muse が入ったもう1台のスマホ\n2. Muse Gadget のトークン"), bottomMarginDp = 0)
                body.item(prepare, bottomMarginDp = 16)
                val flow = card()
                flow.item(label("これからの流れ", 20f), bottomMarginDp = 0)
                flow.item(label("権限を許可 → この端末の名前を変更 → 別端末のMuseで登録 → 完了"), bottomMarginDp = 0)
                body.item(flow, bottomMarginDp = 16)
                body.item(label("設定で引っかかったら、この画面のスクショをMuseに送って進めてください。トークン入力の画面だけはスクショできません。", 13f))
                body.item(button("セットアップをはじめる") { step = 2; showScreen() })
            }
            2 -> {
                val labels = listOf("マイク：イヤホン等・本体からの音声入力", "Bluetooth：イヤホン等の音声経路と登録待ち受け", "通知：画面消灯時の操作", "電池最適化の除外：画面消灯時も通話を維持")
                permissionButtons = labels.mapIndexed { index, value ->
                    body.item(label(value))
                    button("許可する") { requestGroup(index) }.also { body.item(it) }
                }
                body.item(CheckBox(this).apply {
                    text = "電池設定を確認しました（OSの判定と併用）"; minHeight = dp(48)
                    isChecked = batteryAcknowledged()
                    setOnCheckedChangeListener { _, checked -> app.getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("batteryAcknowledged", checked).apply(); render() }
                })
                body.item(button("許可できない場合：アプリ詳細設定") { appDetails() })
                addVoiceCommandSetup(body)
                next = button("") { step = 3; showScreen() }.also { body.item(it) }
            }
            3 -> {
                body.item(label("設定 ＞ 端末情報 ＞ デバイス名\nMuseGadget-<PRODUCT>-XXXXXX\n例：MuseGadget-FLIP-ABCDEF\n末尾は6桁の英数字（A〜Z・0〜9）。MG-接頭辞は予約済みのため使いません。"))
                currentName = label("").also { body.item(it) }
                val recommended = OnboardingValidator.recommendedDeviceName(android.os.Build.MODEL, (1..6).map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".random() }.joinToString(""))
                body.item(label("推奨デバイス名：$recommended"))
                body.item(button("推奨デバイス名をコピー") {
                    val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("device name", recommended))
                    android.widget.Toast.makeText(this, "コピーしました", android.widget.Toast.LENGTH_SHORT).show()
                })
                body.item(button("端末の設定を開く") { openSystem(Settings.ACTION_DEVICE_INFO_SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS) })
                body.item(CheckBox(this).apply {
                    text = "デバイス名を変更済み"; minHeight = dp(48); isChecked = nameConfirmed
                    setOnCheckedChangeListener { _, checked -> nameConfirmed = checked; render() }
                })
                next = button("Muse 登録手順へ進む") { step = 4; showScreen() }.also { body.item(it) }
            }
            4 -> {
                body.item(label("1. トークンを入力し、形式チェックをすべて確認\n2. この端末で「待ち受け開始」\n3. 別端末のMuse（Claudeアプリ）で Settings > Devices > Developer mode > Allow community devices をONにし、新規追加で変更した端末名を選択して登録"))
                body.item(label("トークンはこの端末の入力欄に入力してください。" ,13f))
                token = EditText(this).apply {
                    hint = "Muse Gadget トークン（mgst_…）"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setSingleLine(true); isSaveEnabled = false
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    setText(app.draftToken)
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { app.draftToken = s?.toString().orEmpty(); validateToken() }
                        override fun afterTextChanged(s: Editable?) {}
                    })
                }.also { body.item(it) }
                tokenChecks = label("", 13f).also { body.item(it) }
                body.item(button("トークンを貼り付け") {
                    getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.let { token?.setText(it) }
                })
                body.item(button("入力を消す") { token?.text?.clear(); app.pendingToken = "" })
                pairButton = button("待ち受け開始") { beginPairing() }.also { body.item(it) }
                pairCancel = button("待ち受けを停止") { action(MuseLinkService.STOP_PAIR) }.also { body.item(it) }
                wizardState = label("").also { body.item(it) }
                body.item(button("Bluetooth設定を開く") { openSystem(Settings.ACTION_BLUETOOTH_SETTINGS) })
            }
            5 -> {
                body.item(label("Muse とのペアリングが完了しました。"))
                body.item(label("任意: Galaxy Z Flipのカバー画面からこのアプリを使う場合は、設定の高度な機能（Advanced features）→ Labs → カバー画面でアプリを使用（Apps allowed on cover screen）を有効にし、Good Lock / MultiStarを導入してLauncherウィジェットを有効化（Enable Launcher Widget）して、Launcherウィジェット（Launcher widget）にこのアプリを選んでください。実験機能とSamsung製の別アプリが必要です。詳しい手順はREADMEのカバー画面セットアップを参照してください。"))
                body.item(label("操作画面の「自動開始・自動終了」をONにすると、起動時に1.5秒の猶予を表示し、選択中の通話またはPTT録音を開始します。猶予中はタップで待機へ戻れます。通話成立後の終話、または自動PTTの返信読み上げ自然完了で画面を閉じます。通話中も操作画面で切り替えられ、OFFにすると終話後も画面が残って設定に入れます。既定はOFFです。"))
                body.item(button("操作画面へ進む") { pairAttempt = false; screen = Screen.MAIN; showScreen() })
            }
        }
    }
    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun bluetoothPermissions() = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
    private fun notificationPermissions() = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
    private fun batteryAcknowledged() = app.getSharedPreferences("ui", MODE_PRIVATE).getBoolean("batteryAcknowledged", false)
    private fun permissions(): List<Boolean> = listOf(granted(Manifest.permission.RECORD_AUDIO), bluetoothPermissions().all(::granted),
        OnboardingValidator.notificationsGranted(Build.VERSION.SDK_INT, notificationPermissions().all(::granted)),
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) || batteryAcknowledged())
    private fun requestGroup(index: Int) {
        if (index == 3) { batterySettings(); return }
        val group = when (index) { 0 -> listOf(Manifest.permission.RECORD_AUDIO); 1 -> bluetoothPermissions(); else -> notificationPermissions() }
        val missing = group.filterNot(::granted)
        if (missing.isEmpty()) { render(); return }
        if ((requested and (1 shl index)) != 0 && missing.any { !shouldShowRequestPermissionRationale(it) }) { appDetails(); return }
        requested = requested or (1 shl index)
        requestPermissions(missing.toTypedArray(), 210 + index)
    }
    /** Same permission set manual start requires. Battery-optimization exclusion is
     *  onboarding guidance only; gating auto start on it silently blocked every
     *  pre-v0.11 pairing that never saw the onboarding acknowledgement (v0.12 fix). */
    private fun callPermissions() = granted(Manifest.permission.RECORD_AUDIO) &&
        bluetoothPermissions().all(::granted) && notificationPermissions().all(::granted)
    private fun conditions() = AutoCallController.Conditions(app.ui.autoCallAndClose && pttAllowsAutomaticStart(mode, app.status.pttProbe.value), app.pairing.paired.value,
        callPermissions(), app.status.voiceActive.value || !app.status.voiceAudioClosed.value || app.status.pttProbe.value.active,
        app.status.voiceSnapshot.value.phase, app.status.pairingActive.value, screen == Screen.MAIN,
        busy = app.status.voiceActive.value || app.status.pttProbe.value.active,
        pttBusy = app.status.pttProbe.value.active,
        voiceBusy = app.status.voiceActive.value || app.status.voiceSnapshot.value.phase in setOf(VoicePhase.CONNECTING, VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING),
        coolingDown = SystemClock.elapsedRealtime() < app.status.pttProbe.value.retryAfterMs)
    /** Fixed labels and booleans only; no IDs, bodies, or secret values. */
    private fun autoDiag(): String {
        val c = conditions()
        return "auto=${c.auto} paired=${c.paired} mic=${granted(Manifest.permission.RECORD_AUDIO)} " +
            "bt=${bluetoothPermissions().all(::granted)} notif=${notificationPermissions().all(::granted)} " +
            "battery=${permissions()[3]} active=${c.active} phase=${c.phase} pairing=${c.pairing} " +
            "screen=$screen mode=$mode consumed=${auto.consumed}"
    }
    /** Explicit user launches only. The Activity is exported, so anything not on
     *  this allowlist (other apps' intents included) never auto-dials, and our
     *  notification content intent suppresses even allowlisted actions. */
    private fun launchKind(source: Intent): String = when {
        source.getBooleanExtra(Notifications.SUPPRESS_AUTO, false) -> "notification"
        source.action == Intent.ACTION_MAIN && source.hasCategory(Intent.CATEGORY_LAUNCHER) -> "launcher"
        source.action == Intent.ACTION_MAIN -> "main"
        source.action in listOf(Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND,
            Intent.ACTION_SEARCH_LONG_PRESS) -> "assist"
        source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 -> "history"
        else -> "other"
    }
    private fun considerAuto(fresh: Boolean, isNewIntent: Boolean, source: Intent) {
        val kind = launchKind(source)
        val suppress = kind == "notification" || kind == "other"
        // Recreation (fresh=false, not a new intent) must never re-dial, even though
        // the original launcher intent is still attached.
        val relaunch = isNewIntent && kind in listOf("launcher", "main", "assist", "history")
        val scheduled = auto.launch(fresh, relaunch, suppress, conditions(), SystemClock.elapsedRealtime(),
            assist = kind == "assist")
        app.status.event("Auto: launch kind=$kind fresh=$fresh relaunch=$relaunch suppress=$suppress origin=${if (kind == "assist") "assist-trigger" else "launcher"} ${autoDiag()} -> ${auto.lastReason}")
        if (scheduled) {
            handler.removeCallbacks(graceStart); handler.postDelayed(graceStart, 1500)
        }
        if (auto.pending) scheduleDeferredCloseCheck()
        if (!auto.gracePending) handler.removeCallbacks(graceStart)
        render()
    }
    private fun cancelGrace(reason: String = "user") {
        MuseLinkService.releaseMicRetention()
        autoPtt.clear(); deferredClose.clear()
        handler.removeCallbacks(graceStart); auto.cancelGrace(reason)
        app.status.event("Auto: grace cancelled reason=$reason")
        render()
    }
    /** A launch blocked by transient state retries once conditions clear. */
    private fun retryAuto() {
        if (!auto.pending || retryingAuto || screen != Screen.MAIN) return
        retryingAuto = true
        try {
        val wasPending = auto.pending
        if (auto.retry(conditions(), SystemClock.elapsedRealtime())) {
            handler.removeCallbacks(graceStart); handler.postDelayed(graceStart, 1500)
            app.status.event("Auto: pending retry ${autoDiag()} -> ${auto.lastReason}")
            if (mode == UiMode.PTT) autoConnectNormal()
            render()
        } else if (wasPending && !auto.pending) {
            app.status.event("Auto: pending cleared reason=${auto.lastReason} deferredClose=${deferredClose.reason}")
        }
        } finally { retryingAuto = false }
    }
    private fun validateToken() {
        val checked = OnboardingValidator.token(app.draftToken)
        tokenChecks?.text = listOf(checked.prefix to "mgst_で始まる", checked.length to "12文字以上", checked.noWhitespace to "空白なし").joinToString("\n") { (ok, text) -> "${if (ok) "確認済み" else "未確認"}：$text" }
        tokenChecks?.setTextColor(if (checked.valid) UiTokens.live else UiTokens.secondary)
        pairButton?.isEnabled = checked.valid && !app.status.pairingActive.value && !app.status.voiceActive.value && bluetoothPermissions().all(::granted) && bluetoothOn()
    }
    private fun bluetoothOn() = runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)
    private fun deviceName(): String = if (!bluetoothPermissions().all(::granted)) "Bluetooth権限が必要です" else runCatching {
        getSystemService(BluetoothManager::class.java)?.adapter?.let { if (it.isEnabled) it.name else "Bluetooth OFF" } ?: "Bluetooth非対応"
    }.getOrDefault("名前を取得できません")
    private fun beginPairing() {
        val secret = app.draftToken
        if (!OnboardingValidator.token(secret).valid || !bluetoothPermissions().all(::granted) || !bluetoothOn() || app.status.pairingActive.value || app.status.voiceActive.value) { toast("形式・権限・Bluetoothを確認してください"); return }
        clearMatchingClipboard(secret)
        app.pendingToken = secret; token?.text?.clear(); app.draftToken = ""
        pairAttempt = true
        app.status.pairingActive.value = true; app.status.pairing.value = "Starting"
        if (!action(MuseLinkService.PAIR)) { app.pendingToken = ""; app.status.pairingActive.value = false; app.status.pairing.value = "Failed" }
        render()
    }
    private fun clearMatchingClipboard(secret: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        if (clipboard.primaryClip?.getItemAt(0)?.text?.toString() == secret) {
            if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
    /**
     * v0.30: apply a queued directtalk.set_mode command at a safe moment.
     * Explicit command beats the glasses auto-start reservation and the
     * auto toggle, but call start still passes the existing permission /
     * pairing / visibility gates in beginVoice and the service.
     */
    private fun applyPendingModeSwitch() {
        val pending = app.status.pendingModeSwitch.value ?: return
        val state = ModeSwitchState(mode, app.status.voiceActive.value, app.status.voiceSnapshot.value.phase,
            app.status.voiceAudioClosed.value, app.status.pttProbe.value.active, screen == Screen.MAIN,
            app.pairing.paired.value, app.status.pairingActive.value, resumed,
            autoEnabled = app.ui.autoCallAndClose,
            endedCallForSwitch = modeSwitchEndCallSentFor == pending.id)
        when (decideModeSwitch(pending, state, SystemClock.elapsedRealtime())) {
            ModeSwitchAction.WAIT -> {
                if (modeSwitchWaitLoggedFor != pending.id) {
                    modeSwitchWaitLoggedFor = pending.id
                    app.status.event("ModeSwitch: wait reason=${modeSwitchWaitReason(pending, state)} target=${pending.target} resumed=$resumed")
                }
            }
            ModeSwitchAction.DROP, ModeSwitchAction.ALREADY -> {
                app.status.clearModeSwitch(pending.id)
                MuseLinkService.releaseMicRetention()
                app.status.event("ModeSwitch: dropped target=${pending.target} screen=${modeSwitchScreenLabel(resumed)}")
            }
            ModeSwitchAction.START_CALL -> {
                app.status.clearModeSwitch(pending.id)
                handler.removeCallbacks(graceStart); auto.cancelGrace("mode-switch"); autoPtt.clear()
                action(MuseLinkService.PTT_DISCARD); app.status.clearPttResult()
                mode = UiMode.CALL // temporary switch: lastMode (default) unchanged
                val ok = beginVoice(modeSwitch = true)
                app.status.event("ModeSwitch: start-call ok=$ok screen=${modeSwitchScreenLabel(resumed)} gate=explicit-command")
            }
            ModeSwitchAction.END_CALL -> {
                if (modeSwitchEndCallSentFor != pending.id) {
                    modeSwitchEndCallSentFor = pending.id
                    handler.removeCallbacks(graceStart); auto.suppressAutoClose(); autoPtt.clear(); deferredClose.clear()
                    action(MuseLinkService.VOICE_STOP)
                    app.status.event("ModeSwitch: end-call for ptt")
                }
            }
            ModeSwitchAction.APPLY_PTT_STANDBY -> {
                app.status.clearModeSwitch(pending.id)
                if (modeSwitchEndCallSentFor == pending.id) modeSwitchEndCallSentFor = -1L
                handler.removeCallbacks(graceStart); auto.cancelGrace("mode-switch"); autoPtt.clear()
                mode = UiMode.PTT // temporary switch: lastMode (default) unchanged
                MuseLinkService.releaseMicRetention()
                autoConnectNormal()
                app.status.event("ModeSwitch: ptt-standby screen=${modeSwitchScreenLabel(resumed)}")
            }
            ModeSwitchAction.APPLY_PTT_AND_RECORD -> {
                // v0.33 return path: this switch ended the call and the
                // auto toggle is ON, so flow into PTT recording through
                // the usual 1.5s grace (cancellable) instead of stopping
                // at standby. Deferred auto-close must not fire: the next
                // turn is starting, not finishing.
                app.status.clearModeSwitch(pending.id)
                if (modeSwitchEndCallSentFor == pending.id) modeSwitchEndCallSentFor = -1L
                handler.removeCallbacks(graceStart); auto.cancelGrace("mode-switch"); autoPtt.clear()
                deferredClose.clear()
                mode = UiMode.PTT // temporary switch: lastMode (default) unchanged
                MuseLinkService.retainMicForModeSwitch()
                autoConnectNormal()
                val scheduled = auto.queueModeSwitchPtt(conditions(), SystemClock.elapsedRealtime())
                if (scheduled) {
                    handler.removeCallbacks(graceStart); handler.postDelayed(graceStart, 1500)
                } else if (auto.pending) {
                    // Cooldown / cleanup tail: re-check until it clears.
                    scheduleDeferredCloseCheck()
                }
                app.status.event("ModeSwitch: ptt-record scheduled=$scheduled pending=${auto.pending} reason=${auto.lastReason} screen=${modeSwitchScreenLabel(resumed)} gate=explicit-command")
            }
        }
    }
    private fun changeMode(selected: UiMode) {
        deferredClose.clear()
        app.status.clearModeSwitch()
        if (auto.gracePending || auto.pending || app.status.pttProbe.value.active || mode == selected) return
        action(MuseLinkService.PTT_DISCARD); app.status.clearPttResult()
        autoPtt.clear()
        mode = selected; app.ui.lastMode = selected
        if (selected == UiMode.PTT) autoConnectNormal()
        render()
    }
    private fun beginAutomaticPtt(modeSwitch: Boolean = false, assist: Boolean = false): Boolean {
        autoPtt.begin(app.status.pttProbe.value, app.status.automaticPttRejections.value)
        // Grace has been consumed; the recording-only Service preflight is independent of normal link.
        app.status.autoGrace.value = false
        val ok = MuseLinkService.start(this, MuseLinkService.PTT_PROBE, automaticPtt = true,
            modeSwitch = modeSwitch, assistTrigger = assist)
        if (!ok) autoPtt.clear()
        return ok
    }
    private fun observeAutoPtt() {
        val p = app.status.pttProbe.value
        // A deferred close from an earlier completion runs as soon as both
        // queues are gone (started, expired, or dropped).
        if (deferredClose.shouldClose(p, auto.pending || auto.gracePending,
                app.status.pendingModeSwitch.value != null,
                app.ui.autoCallAndClose, screen == Screen.MAIN)) {
            app.status.event("Auto: close after defer resumed=$resumed visible=${app.activityVisible}")
            finish(); return
        }
        val result = autoPtt.observe(p, app.status.automaticPttRejections.value,
            resumed, app.activityVisible, screen == Screen.MAIN, app.ui.autoCallAndClose) ?: return
        if (result == AutoCloseResult.CLOSED && (auto.pending || app.status.pendingModeSwitch.value != null)) {
            // A glasses trigger / mode switch queued while this turn was
            // finishing (v0.29/v0.30): stay open for it, but remember the
            // close so queue expiry/drop cannot strand the completed
            // screen (v0.32).
            val why = if (auto.pending) "queued-trigger" else "queued-mode-switch"
            deferredClose.defer(p.sessionId, why)
            app.status.event("Auto: close deferred reason=$why")
            scheduleDeferredCloseCheck()
        } else if (result == AutoCloseResult.CLOSED) {
            app.status.event("Auto: close result=CLOSED resumed=$resumed visible=${app.activityVisible} completedInForeground=${p.completedInForeground}")
            finish()
        } else app.status.event("Auto: close skipped reason=$result")
    }
    private fun pttOrb() {
        deferredClose.clear()
        autoPtt.awaiting = false
        val ui = UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = app.status.pttProbe.value))
        when (ui.pttPrimaryAction) {
            PttPrimaryAction.SPEAK_STOP -> action(MuseLinkService.PTT_SPEAK_STOP)
            PttPrimaryAction.STOP_SEND -> action(MuseLinkService.PTT_STOP)
            PttPrimaryAction.DISCARD -> action(MuseLinkService.PTT_DISCARD)
            PttPrimaryAction.RETRY -> retryPtt()
            PttPrimaryAction.RECORD -> {
                autoPtt.clear()
                val missing = (listOf(Manifest.permission.RECORD_AUDIO) + bluetoothPermissions() + notificationPermissions()).filterNot(::granted)
                if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 204); return }
                action(MuseLinkService.PTT_PROBE)
            }
            else -> Unit
        }
    }
    private fun retryPtt() {
        val p = app.status.pttProbe.value
        if (p.retryMayDuplicate)
            AlertDialog.Builder(this).setMessage("送信できたか不明です。再送すると二重投稿になる場合があります。メインchatで確認できます。")
                .setPositiveButton("再送する") { _, _ -> if (app.status.pttProbe.value.sessionId == p.sessionId) action(MuseLinkService.PTT_RETRY) }
                .setNegativeButton("戻る", null).show()
        else action(MuseLinkService.PTT_RETRY)
    }
    private fun beginVoice(afterRequest: Boolean = false, modeSwitch: Boolean = false, assist: Boolean = false): Boolean {
        val required = listOf(Manifest.permission.RECORD_AUDIO) + bluetoothPermissions() + notificationPermissions()
        val missing = required.filterNot(::granted)
        if (missing.isNotEmpty()) {
            if (afterRequest) { toast("アプリ詳細設定で権限を許可してください"); appDetails() }
            else requestPermissions(missing.toTypedArray(), 203)
            return false
        }
        if (!app.pairing.paired.value || app.status.pairingActive.value || app.status.voiceActive.value || !app.status.voiceAudioClosed.value || app.status.pttProbe.value.active) return false
        return action(MuseLinkService.VOICE_TEST, modeSwitch = modeSwitch, assist = assist)
    }
    /** Consider normal link only after the auto-call controller has evaluated the entry. */
    private fun autoConnectNormal(recreated: Boolean = false, allowed: Boolean = true) {
        val result = connectNormalLink(AutoLinkConditions(app.pairing.paired.value,
            notificationPermissions().all(::granted), normalLinkAutoBlocked(mode, auto.gracePending, auto.pending, app.status.voiceActive.value),
            !app.status.voiceAudioClosed.value || app.status.voiceSnapshot.value.phase == VoicePhase.ENDING,
            recreated, isFinishing, allowed, pairing = app.status.pairingActive.value,
            running = app.status.running.value && app.status.linkConnected.value)) { MuseLinkService.start(this, MuseLinkService.START) }
        app.status.autoLink.value = result
        app.status.event("AutoLink: $result")
    }
    private fun installTtsData() {
        val install = Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        try {
            if (install.resolveActivity(packageManager) != null) startActivity(install)
            else toast("端末の設定からテキスト読み上げの日本語音声を導入してください")
        } catch (_: RuntimeException) { toast("端末の設定からテキスト読み上げの日本語音声を導入してください") }
    }
    private fun beginLink(selected: String) {
        val missing = notificationPermissions().filterNot(::granted)
        if (missing.isNotEmpty()) { notificationAction = selected; requestPermissions(missing.toTypedArray(), 202) }
        else action(selected)
    }
    private fun action(selected: String, modeSwitch: Boolean = false, assist: Boolean = false): Boolean {
        val ok = MuseLinkService.start(this, selected, app.status.pttProbe.value.sessionId,
            modeSwitch = modeSwitch, assistTrigger = assist)
        if (!ok) toast("サービスを開始できません。アプリを開いた状態で再試行してください")
        return ok
    }
    private fun render() {
        if (!::root.isInitialized) return
        if (selectExpiredGuide()) { showScreen(); return }
        applyAssistLockPolicy()
        if (screenDeferredForUnlock) return
        app.status.autoGrace.value = auto.gracePending
        val snapshot = app.status.voiceSnapshot.value
        observeAutoPtt()
        retryAuto()
        applyPendingModeSwitch()
        observeAutoPtt()
        // v0.35: maintain the normal link from launch, not only after a
        // manual PTT tap. A glasses trigger in call mode skips auto-connect
        // (grace/voice blocks), and nothing retried it after the call, so
        // the node looked offline until PTT was touched by hand. Throttled
        // re-checks here connect it once the call/grace clears.
        if (screen == Screen.MAIN && app.pairing.paired.value && !app.status.voiceActive.value &&
            !app.status.linkConnected.value &&
            SystemClock.elapsedRealtime() - lastAutoLinkAttemptMs > 10_000) {
            lastAutoLinkAttemptMs = SystemClock.elapsedRealtime()
            autoConnectNormal()
        }
        if (screen == Screen.ONBOARDING && step == 4 && pairAttempt && app.status.pairing.value == "Paired" && app.pairing.paired.value) {
            app.draftToken = ""; step = 5; showScreen(); return
        }
        when (screen) {
            Screen.MAIN -> {
                val state = currentUiState()
                if (previousUi != state) {
                    if (previousUi?.surface != state.surface) { root.background = UiTokens.background(state.surface); systemBars(state.surface) }
                    previousUi = state
                    capsule.render(state); settings.isEnabled = state.settingsEnabled
                    // Enabled must read as tappable: ink edge and ink text on
                    // light surfaces, white edge and text on the dark call
                    // surface. Blocked is an explicit grey, not just paler.
                    val settingsLight = state.surface == Surface.LIGHT
                    settings.alpha = if (state.settingsEnabled) 1f else 0.55f
                    settings.setTextColor(when {
                        !state.settingsEnabled -> if (settingsLight) UiTokens.secondary else UiTokens.subtleDark
                        settingsLight -> UiTokens.ink
                        else -> UiTokens.white
                    })
                    settings.background = UiTokens.pill(this,
                        when {
                            !state.settingsEnabled -> if (settingsLight) UiTokens.track else UiTokens.glass
                            settingsLight -> UiTokens.white
                            else -> UiTokens.glass
                        },
                        when {
                            !state.settingsEnabled -> if (settingsLight) UiTokens.border else UiTokens.glassBorder
                            settingsLight -> UiTokens.ink
                            else -> UiTokens.white
                        }, strokeDp = 1)
                    settings.contentDescription = when (state.settingsAccess) {
                        SettingsAccess.END_CALL_AND_OPEN -> "設定（通話を終了して開く）"
                        SettingsAccess.CANCEL_PTT_RECORDING_AND_OPEN -> "設定（録音を破棄して開く）"
                        SettingsAccess.CANCEL_AUTO_AND_OPEN -> "設定（自動開始を取り消して開く）"
                        SettingsAccess.BLOCKED -> "設定（現在は開けません）"
                        SettingsAccess.OPEN -> "設定"
                    }
                    // The diagnostic entry must never end a call by surprise.
                    diagnosticMore.isEnabled = state.settingsAccess == SettingsAccess.OPEN ||
                        state.settingsAccess == SettingsAccess.CANCEL_AUTO_AND_OPEN
                    diagnosticMore.alpha = if (diagnosticMore.isEnabled) 1f else 0.45f
                    meta.text = state.metaText; meta.setTextColor(if (state.surface == Surface.LIGHT) UiTokens.secondary else UiTokens.subtleDark)
                    meta.visibility = if (state.modeSwitchVisible) View.INVISIBLE else View.VISIBLE
                    modeRow.visibility = if (state.modeSwitchVisible) View.VISIBLE else View.INVISIBLE
                    ptt.isEnabled = state.modeSwitchEnabled; call.isEnabled = state.modeSwitchEnabled
                    ptt.isSelected = mode == UiMode.PTT; call.isSelected = mode == UiMode.CALL
                    modeRow.background = UiTokens.pill(this,
                        if (state.surface == Surface.LIGHT) UiTokens.track else UiTokens.glass)
                    listOf(call to UiMode.CALL, ptt to UiMode.PTT).forEach { (button, buttonMode) ->
                        val selected = mode == buttonMode
                        button.alpha = 1f
                        button.setTextColor(when {
                            selected -> UiTokens.white
                            state.surface == Surface.LIGHT -> UiTokens.secondary
                            else -> UiTokens.subtleDark
                        })
                        button.background = UiTokens.pill(this,
                            if (selected) UiTokens.ink else UiTokens.transparent)
                    }
                    autoSwitch.isEnabled = state.autoSwitchEnabled; autoSwitch.isChecked = app.ui.autoCallAndClose; autoSwitch.alpha = 1f
                    val light = state.surface == Surface.LIGHT
                    autoCard.background = UiTokens.pill(this, if (light) UiTokens.white else UiTokens.glass, if (light) UiTokens.border else UiTokens.glassBorder, 18)
                    autoLabel.setTextColor(if (light) UiTokens.ink else UiTokens.white)
                    autoInfo.setTextColor(if (light) UiTokens.secondary else UiTokens.subtleDark)
                    autoInfo.background = UiTokens.pill(this,
                        if (light) UiTokens.white else UiTokens.glass,
                        if (light) UiTokens.border else UiTokens.glassBorder, 20)
                    orb.render(state); orb.setRunning(started)
                    aux.text = state.auxText; aux.setTextColor(if (light) UiTokens.secondary else UiTokens.subtleDark)
                    aux.visibility = View.VISIBLE
                    extend.visibility = if (state.showExtend) View.VISIBLE else View.INVISIBLE
                    pttControls.visibility = if (state.showPttDiscard) View.VISIBLE else View.INVISIBLE
                    pttDiscard.visibility = if (state.showPttDiscard) View.VISIBLE else View.GONE
                    pttDiscard.text = "破棄する"
                    pttDiscard.setOnClickListener { action(MuseLinkService.PTT_DISCARD) }
                    end.render(state)
                    diagnostic.setTextColor(if (light) UiTokens.secondary else UiTokens.subtleDark)
                    diagnosticPrevious.setTextColor(if (light) UiTokens.secondary else UiTokens.subtleDark)
                }
                if (snapshot.phase == VoicePhase.IDLE && !app.status.voiceActive.value && !auto.gracePending &&
                    app.ui.autoCallAndClose && (auto.pending || auto.lastReason.startsWith("blocked-") ||
                        auto.lastReason.startsWith("start-blocked-"))) {
                    currentAutoHint = if (auto.pending) "自動開始を待っています（${auto.lastReason}）"
                        else "自動開始できません（${auto.lastReason.removePrefix("blocked-").removePrefix("start-blocked-")}）。診断ログを確認してください"
                } else {
                    currentAutoHint = state.autoHintText
                }
                val lines = app.status.logs.value
                diagnostic.text = "v${BuildConfig.VERSION_NAME} ・ " + (lines.lastOrNull() ?: "待機")
                diagnosticPrevious.text = lines.dropLast(1).lastOrNull().orEmpty()
                diagnosticPrevious.visibility = if (expanded) View.VISIBLE else View.INVISIBLE
                diagnosticMore.visibility = if (expanded) View.VISIBLE else View.INVISIBLE
                retryAuto()
            }
            Screen.SETTINGS, Screen.DEVELOPER -> {
                systemBars(Surface.LIGHT)
                refreshVoiceSetup()
                val unlocked = !app.status.voiceActive.value && snapshot.phase == VoicePhase.IDLE && !app.status.pairingActive.value && !app.status.pttProbe.value.active
                settingsControls.forEach { it.isEnabled = unlocked }
                settingsAuto?.isChecked = app.ui.autoCallAndClose
                val needsJapanese = app.status.tts.value.availability == TtsAvailability.MISSING_JAPANESE_DATA
                ttsGuide?.visibility = if (needsJapanese) View.VISIBLE else View.GONE
                ttsInstall?.visibility = if (needsJapanese) View.VISIBLE else View.GONE
                pairingRecords?.text = gg.neighbor.musedive.core.pairing.pairingHistoryLines(app.pairing.paired.value, app.pairing.metadata.value).joinToString("\n")
                logView?.text = app.status.logs.value.joinToString("\n")
            }
            Screen.EXPIRED_GUIDE -> systemBars(Surface.LIGHT)
            Screen.ONBOARDING -> {
                systemBars(Surface.LIGHT)
                if (step == 2) refreshVoiceSetup()
                if (step == 2) {
                    val permissions = permissions()
                    permissionButtons.forEachIndexed { index, button -> button.text = if (permissions[index]) "許可済み" else "許可する"; button.isEnabled = !permissions[index]; button.background = UiTokens.pill(this, if (permissions[index]) UiTokens.live else UiTokens.ink) }
                    val remaining = permissions.count { !it }
                    next?.text = if (remaining == 0) "次へ進む" else "次へ（あと${remaining}つ許可が必要）"
                    next?.isEnabled = remaining == 0
                }
                if (step == 3) {
                    val permissions = bluetoothPermissions().all(::granted)
                    val on = permissions && bluetoothOn()
                    val valid = on && OnboardingValidator.deviceName(deviceName())
                    currentName?.text = OnboardingValidator.deviceNameGuidance(permissions, on, valid)
                    next?.isEnabled = nameConfirmed && valid
                }
                if (step == 4) {
                    validateToken(); pairCancel?.isEnabled = app.status.pairingActive.value
                    pairButton?.text = if (app.status.pairingActive.value) "待ち受け中…" else "待ち受け開始"
                    token?.isEnabled = !app.status.pairingActive.value
                    wizardState?.text = when {
                        !bluetoothPermissions().all(::granted) -> "Bluetooth権限が必要です。前へ戻って許可してください。"
                        !bluetoothOn() -> "BluetoothがOFFです。設定でONにしてください。"
                        app.status.pairingActive.value -> "別端末でデバイスを選んで登録してください。待ち受けを停止できます。"
                        app.status.pairing.value.startsWith("Failed") -> "登録できませんでした。入力・Bluetooth・別端末の設定を確認し、再試行してください。"
                        else -> "形式チェック後に、この端末の待ち受けを開始してください。"
                    }
                }
            }
        }
        if (app.status.pairingActive.value) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    @Suppress("DEPRECATION")
    private fun systemBars(surface: Surface) {
        val light = surface == Surface.LIGHT
        window.statusBarColor = if (light) UiTokens.canvas else UiTokens.dark
        window.navigationBarColor = if (light) UiTokens.canvas else UiTokens.dark
        window.decorView.systemUiVisibility = if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
    }
    private fun wizardBack() {
        if (app.status.pairingActive.value) { action(MuseLinkService.STOP_PAIR); exitWizard(); return }
        if (step > 1) { step--; showScreen() } else exitWizard()
    }
    private fun exitWizard() {
        app.draftToken = ""; app.pendingToken = ""
        if (rePair || app.pairing.paired.value) { screen = Screen.SETTINGS; showScreen() } else finish()
    }
    @Deprecated("Native Activity Back dispatcher")
    override fun onBackPressed() {
        when (screen) { Screen.SETTINGS -> { screen = Screen.MAIN; showScreen() }; Screen.DEVELOPER -> { screen = Screen.SETTINGS; showScreen() }; Screen.ONBOARDING -> exitWizardSafely(); Screen.EXPIRED_GUIDE -> finish(); Screen.MAIN -> if (auto.gracePending) cancelGrace() else super.onBackPressed() }
    }
    private fun exitWizardSafely() { if (app.status.pairingActive.value) action(MuseLinkService.STOP_PAIR); exitWizard() }
    private fun appDetails() { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    private fun batterySettings() { openSystem(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, Settings.ACTION_SETTINGS) }
    private fun openSystem(action: String, fallback: String = Settings.ACTION_SETTINGS): Boolean {
        if (runCatching { startActivity(Intent(action)) }.isSuccess) return true
        val opened = runCatching { startActivity(Intent(fallback)) }.isSuccess
        if (!opened) toast("端末の設定アプリから開いてください")
        return opened
    }
    @Deprecated("Native Activity result dispatcher")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 220) {
            val held = Build.VERSION.SDK_INT >= 29 &&
                getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
            val elapsed = if (voiceSetupRoleRequestedAtMs > 0)
                SystemClock.elapsedRealtime() - voiceSetupRoleRequestedAtMs else Long.MAX_VALUE
            voiceSetupRoleRequestedAtMs = 0L
            val result = classifyAssistantRoleResult(held, elapsed)
            app.status.event("VoiceSetup: role-request result=${assistantRoleResultLabel(result)}")
            when (result) {
                AssistantRoleResult.GRANTED -> voiceSetupMessage = null
                AssistantRoleResult.IMMEDIATE_CANCEL -> assistantRoleSettingsFallback("immediate-cancel")
                AssistantRoleResult.CANCELED -> voiceSetupMessage =
                    "選択は変更されませんでした。もう一度押すか、端末の設定→アプリ→デフォルトアプリ→デジタルアシストアプリから選んでください。"
            }
            refreshVoiceSetup(); render()
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 202 && notificationPermissions().all(::granted)) action(notificationAction)
        if (requestCode == 203) handler.post { beginVoice(true) }
        render(); retryAuto()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        settingsRequestId++; settingsDismissPending = false
        assistSession = launchKind(intent) == "assist"
        assistWakeRequested = assistSession
        if (launchKind(intent) in listOf("launcher", "main", "assist", "history") && app.pairing.paired.value) {
            if (screen == Screen.ONBOARDING) {
                // Clear the editable view first: its watcher writes draftToken.
                token?.text?.clear(); app.draftToken = ""; app.pendingToken = ""
                if (app.status.pairingActive.value) action(MuseLinkService.STOP_PAIR)
                rePair = false; pairAttempt = false
            }
            // v0.34: relaunch into a surviving activity also returns to
            // the default mode; a completed result no longer blocks it.
            run {
                val decision = decideLaunchMode(false, true, launchKind(intent), mode, mode,
                    app.ui.lastMode, app.status.pttProbe.value, app.status.voiceActive.value,
                    auto.gracePending || auto.pending)
                mode = decision.mode
                if (decision.clearCompletedPtt) app.status.clearPttResult()
                app.status.event("LaunchMode: mode=$mode reason=${decision.reason} kind=${launchKind(intent)} fresh=false phase=${app.status.pttProbe.value.phase}")
            }
            screen = Screen.MAIN; showScreen()
        }
        if (selectExpiredGuide()) showScreen()
        applyAssistLockPolicy()
        considerAuto(false, true, intent)
        autoConnectNormal(allowed = launchKind(intent) in listOf("launcher", "main", "assist", "history"))
    }
    override fun onSaveInstanceState(outState: Bundle) {
        // No token or editable secret is written to Bundle or view state.
        outState.putString("notificationAction", notificationAction)
        outState.putString("screen", screen.name); outState.putInt("step", step); outState.putString("mode", mode.name)
        outState.putBoolean("rePair", rePair); outState.putBoolean("pairAttempt", pairAttempt); outState.putBoolean("nameConfirmed", nameConfirmed)
        outState.putInt("requested", requested); outState.putBoolean("autoStartConsumed", auto.consumed)
        outState.putLong("autoCloseSessionId", autoPtt.sessionId ?: 0L)
        outState.putBoolean("awaitingAutoPtt", autoPtt.awaiting); outState.putLong("autoPttBaseline", autoPtt.baseline)
        outState.putLong("autoPttRejectionBaseline", autoPtt.rejectionBaseline)
        outState.putBoolean("autoOrigin", auto.autoOrigin); outState.putBoolean("hadReady", auto.hadAudioReady)
        outState.putBoolean("assistSession", assistSession)
        outState.putString("previousPhase", auto.previousPhase.name); outState.putBoolean("finishConsumed", auto.finishConsumed)
        super.onSaveInstanceState(outState)
    }
    private fun orbIfPresent(run: Boolean) { if (::orb.isInitialized) orb.setRunning(run) }
    override fun onStart() { super.onStart(); started = true; if (screen == Screen.MAIN) orbIfPresent(true) }
    override fun onStop() { started = false; orbIfPresent(false); super.onStop() }
    override fun onResume() {
        super.onResume(); resumed = true; app.activityVisible = true
        if (!keyguard.isKeyguardLocked) clearAssistLockSession() else applyAssistLockPolicy()
        render()
        if (screen == Screen.SETTINGS) MuseLinkService.refreshTtsAvailability()
        if (auto.resumeGrace(SystemClock.elapsedRealtime())) {
            handler.removeCallbacks(graceStart); handler.postDelayed(graceStart, 1500)
            app.status.event("Auto: grace resumed after pause")
            render()
        }
        retryAuto()
    }
    override fun onPause() {
        autoPopup?.dismiss(); autoPopup = null
        if (!keyguard.isKeyguardLocked) assistSession = false
        assistWakeRequested = false; applyAssistLockPolicy()
        resumed = false; app.activityVisible = false
        // Closing the Flip during grace must not erase the launch intent (v0.12).
        if (auto.gracePending && !auto.modeSwitchOrigin && !auto.assistOrigin) { handler.removeCallbacks(graceStart); auto.deferGrace(SystemClock.elapsedRealtime()); app.status.event("Auto: grace deferred by pause") }
        else if (auto.gracePending) app.status.event("Auto: grace kept screen-off gate=${if (auto.modeSwitchOrigin) "explicit-command" else "assist-trigger"}")
        super.onPause()
    }
    override fun onDestroy() {
        settingsRequestId++
        unregisterReceiver(unlockReceiver)
        uiScope.cancel(); handler.removeCallbacksAndMessages(null); super.onDestroy()
    }
    /** Explanation lives behind the (i) button instead of a permanent line. */
    private fun showAutoInfo() {
        autoPopup?.dismiss()
        val text = label(currentAutoHint.ifEmpty { "自動開始・自動終了" }, 13f).apply {
            setTextColor(UiTokens.white); setPadding(dp(16), dp(12), dp(16), dp(12))
            background = UiTokens.pill(this@MainActivity, UiTokens.ink, UiTokens.transparent, 16)
        }
        val width = minOf(dp(320), resources.displayMetrics.widthPixels - dp(32))
        autoPopup = PopupWindow(text, width, WindowManager.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setOnDismissListener { autoPopup = null }
            showAsDropDown(autoInfo, -width + dp(40), dp(4))
        }
    }
    private fun toast(value: String) { Toast.makeText(this, value, Toast.LENGTH_LONG).show() }
}
