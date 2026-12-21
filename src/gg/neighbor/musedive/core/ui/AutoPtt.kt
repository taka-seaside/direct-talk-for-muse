// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import gg.neighbor.musedive.core.link.PttResult
import gg.neighbor.musedive.core.link.RecordOutcome
import gg.neighbor.musedive.core.tts.SpeechNotice

fun restoredMode(value: String?) = UiMode.entries.firstOrNull { it.name == value } ?: UiMode.CALL
fun pttAllowsAutomaticStart(mode: UiMode, p: PttProbeSnapshot) =
    if (mode == UiMode.CALL) !p.active && p.phase != PttPhase.RETRY_PENDING
    else p.phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED)
fun normalLinkAutoBlocked(mode: UiMode, grace: Boolean, pending: Boolean, voice: Boolean) =
    pending || (grace && mode == UiMode.CALL) || voice

data class PttRecordingConditions(val paired: Boolean, val permissions: Boolean, val visible: Boolean,
    val voiceBusy: Boolean, val pairing: Boolean, val pttBusy: Boolean, val coolingDown: Boolean,
    val phase: PttPhase) {
    val allowed get() = paired && permissions && visible && !voiceBusy && !pairing && !pttBusy &&
        !coolingDown && phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED)
}
enum class AutoCloseResult { CLOSED, USER_STOPPED_TTS, TTS_UNAVAILABLE, NO_REPLY, RETRY_PENDING, NOT_AUTO_TURN, BACKGROUND, CANCELED, FAILED, AUTO_DISABLED }
/** null means still running. The caller clears its session binding for every terminal result. */
fun autoPttClose(sessionId: Long?, p: PttProbeSnapshot, foreground: Boolean, autoEnabled: Boolean = true): AutoCloseResult? = when {
    sessionId == null || sessionId != p.sessionId || !p.automatic -> AutoCloseResult.NOT_AUTO_TURN
    !autoEnabled -> AutoCloseResult.AUTO_DISABLED
    p.phase == PttPhase.RETRY_PENDING -> AutoCloseResult.RETRY_PENDING
    p.phase == PttPhase.IDLE && p.recording.recordOutcome in setOf(RecordOutcome.TOO_SHORT,
        RecordOutcome.SILENT, RecordOutcome.ABORTED) -> AutoCloseResult.FAILED
    p.phase == PttPhase.IDLE || p.phase == PttPhase.CANCELLING -> AutoCloseResult.CANCELED
    p.speechNotice == SpeechNotice.STOPPED -> AutoCloseResult.USER_STOPPED_TTS
    p.speechNotice in setOf(SpeechNotice.UNAVAILABLE, SpeechNotice.FAILED) -> AutoCloseResult.TTS_UNAVAILABLE
    p.result != null && p.result !in PttRecordingSession.SPEAKABLE -> AutoCloseResult.NO_REPLY
    p.phase != PttPhase.COMPLETED -> null
    p.result == null -> AutoCloseResult.FAILED
    // Pocket use: an automatic turn that finished read-aloud naturally closes
    // even when completion happened with the screen off / activity invisible.
    // `foreground` here means "on the main screen"; visibility no longer gates.
    !foreground -> AutoCloseResult.BACKGROUND
    else -> AutoCloseResult.CLOSED
}

/** Activity-owned state, saved across recreation. Rejections are monotonic, so conflated flows
 * and recreation cannot lose an asynchronous refusal or bind a later manual turn. */
class AutoPttObserver(var sessionId: Long? = null, var awaiting: Boolean = false,
    var baseline: Long = 0, var rejectionBaseline: Long = 0) {
    fun begin(p: PttProbeSnapshot, rejections: Long) {
        sessionId = null; awaiting = true; baseline = p.sessionId; rejectionBaseline = rejections
    }
    fun clear() { sessionId = null; awaiting = false }
    fun observe(p: PttProbeSnapshot, rejections: Long, resumed: Boolean, visible: Boolean,
        mainScreen: Boolean, autoEnabled: Boolean): AutoCloseResult? {
        if (awaiting && rejections != rejectionBaseline) clear()
        if (awaiting && p.sessionId != baseline) {
            awaiting = false
            if (p.automatic) sessionId = p.sessionId
        }
        val id = sessionId ?: return null
        // Defer only a natural completion while the user is on another screen
        // (settings/onboarding): keep the binding so returning to MAIN closes
        // it. Every other terminal result clears at once. Screen-off /
        // invisible on MAIN closes immediately, so a pocket turn does not
        // leave the cover screen behind. resumed/visible are kept in the
        // signature for call-site diagnostics; they no longer gate closing.
        val result = autoPttClose(id, p, mainScreen, autoEnabled) ?: return null
        if (result == AutoCloseResult.BACKGROUND) return null
        clear()
        return result
    }
}

/**
 * v0.32: a natural completion whose close was deferred for a queued
 * glasses trigger (v0.29) or a queued mode switch (v0.30) must not be
 * forgotten. The observer binding is already cleared when CLOSED is
 * reported, so without this the screen stayed on the completed state
 * forever if the queue expired or was dropped instead of starting.
 * Fixed labels only; no bodies or identifiers.
 */
class DeferredAutoClose {
    var sessionId: Long? = null; private set
    var reason: String = "none"; private set
    fun defer(id: Long, why: String) { sessionId = id; reason = why }
    fun clear() { sessionId = null; reason = "none" }
    /** True when the deferred close may finally run. Clears itself when
     *  the turn is superseded, auto was turned off, or the user left MAIN
     *  for another screen (returning must not surprise-close later). */
    fun shouldClose(p: PttProbeSnapshot, queuedTrigger: Boolean, queuedModeSwitch: Boolean,
        autoEnabled: Boolean, mainScreen: Boolean): Boolean {
        val id = sessionId ?: return false
        if (p.sessionId != id || p.phase != PttPhase.COMPLETED || !autoEnabled || !mainScreen) {
            clear(); return false
        }
        if (queuedTrigger || queuedModeSwitch) return false
        clear(); return true
    }
}

/** Stamp the first COMPLETED publication once per session, never again on cooldown updates. */
class PttCompletionStamp {
    private var sessionId = -1L
    private var completedInForeground: Boolean? = null
    @Synchronized fun publish(p: PttProbeSnapshot, visible: Boolean): PttProbeSnapshot {
        if (sessionId != p.sessionId) { sessionId = p.sessionId; completedInForeground = null }
        if (p.phase == PttPhase.COMPLETED && completedInForeground == null) completedInForeground = visible
        return p.copy(completedInForeground = completedInForeground == true)
    }
}

/** Fixed per font configuration, independent of the current one/two-line message. */
fun twoLineSlotHeight(sp: Int, paddingPx: Int, minimumPx: Int, scaledDensity: Float): Int =
    maxOf(minimumPx, kotlin.math.ceil(2 * sp * scaledDensity * 1.3f).toInt() + paddingPx)

/** Geometry uses physical px with explicit densities, and is shared with the actual renderer. */
data class OrbGeometry(val radius: Float, val innerRadius: Float, val labelPx: Float, val subPx: Float)
/** Compact fixed rows, including padding and the gap before the end button. All values are dp. */
object CompactMainLayout {
    const val HORIZONTAL_PADDING_DP = 12
    const val VERTICAL_PADDING_DP = 4
    const val HEADER_HEIGHT_DP = 48
    const val MODE_HEIGHT_DP = 40
    const val AUTO_HEIGHT_DP = 48
    const val SWITCH_HEIGHT_DP = 48
    const val AUTO_VERTICAL_PADDING_DP = 0
    const val ROW_MARGIN_DP = 4
    const val ORB_BOTTOM_MARGIN_DP = 3
    const val END_HEIGHT_DP = 56
    const val FIXED_HEIGHT_DP = VERTICAL_PADDING_DP * 2 + HEADER_HEIGHT_DP + MODE_HEIGHT_DP +
        AUTO_HEIGHT_DP + END_HEIGHT_DP + ROW_MARGIN_DP * 4 + ORB_BOTTOM_MARGIN_DP

    // Short tier (window height <=400dp, e.g. cover screen letterboxed):
    // trim fixed rows further so the orb slot, not the chrome, gets the space.
    const val SHORT_VERTICAL_PADDING_DP = 2
    const val SHORT_HEADER_HEIGHT_DP = 42
    const val SHORT_MODE_HEIGHT_DP = 34
    const val SHORT_ROW_MARGIN_DP = 2
    const val SHORT_FIXED_HEIGHT_DP = SHORT_VERTICAL_PADDING_DP * 2 + SHORT_HEADER_HEIGHT_DP +
        SHORT_MODE_HEIGHT_DP + AUTO_HEIGHT_DP + END_HEIGHT_DP + SHORT_ROW_MARGIN_DP * 4 +
        ORB_BOTTOM_MARGIN_DP

    fun orbSlotHeightDp(viewportHeightDp: Int) = (viewportHeightDp - FIXED_HEIGHT_DP).coerceAtLeast(0)
    fun shortOrbSlotHeightDp(viewportHeightDp: Int) =
        (viewportHeightDp - SHORT_FIXED_HEIGHT_DP).coerceAtLeast(0)
}

/** A zero-width string needs no shrinking; a zero allowance hides any nonempty string. */
fun orbTextWidthScale(measuredWidth: Float, allowedWidth: Float): Float = when {
    !measuredWidth.isFinite() || !allowedWidth.isFinite() -> 0f
    measuredWidth <= 0f -> 1f
    allowedWidth <= 0f -> 0f
    else -> minOf(1f, allowedWidth / measuredWidth)
}

fun orbGeometry(width: Float, height: Float, density: Float, scaledDensity: Float,
    compact: Boolean = false): OrbGeometry {
    if (!width.isFinite() || !height.isFinite() || !density.isFinite() || !scaledDensity.isFinite() ||
        density <= 0f || scaledDensity <= 0f) return OrbGeometry(0f, 0f, 0f, 0f)
    if (compact) {
        val radius = (minOf(width, height) / 2 - 3 * density).coerceIn(0f, 135 * density)
        val inner = minOf(radius * .92f, ((radius - 1.5f * density - .8f * density) / 1.035f).coerceAtLeast(0f))
        return OrbGeometry(radius, inner, minOf(27 * scaledDensity, radius * .24f),
            minOf(17 * scaledDensity, radius * .17f))
    }
    val radius = (minOf(width, height) / 2 - 6 * density).coerceIn(0f, 190 * density)
    return OrbGeometry(radius, radius * .90f, minOf(27 * scaledDensity, radius * .21f),
        minOf(17 * scaledDensity, radius * .15f))
}

/** Connection work proceeds during capture and retained-WAV waiting, but cannot rotate an upload's credentials. */
fun normalLinkMaintenanceBlocked(phase: PttPhase) = phase in setOf(PttPhase.SUBSCRIBING,
    PttPhase.SENDING, PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING, PttPhase.CANCELLING)
