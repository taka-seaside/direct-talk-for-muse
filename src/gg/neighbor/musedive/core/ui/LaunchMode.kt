// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

/**
 * v0.34: which mode a launch shows.
 *
 * A mode-switch command is temporary and never rewrites lastMode, so a
 * fresh launch (or a relaunch intent into a surviving activity) must
 * return to the default mode. Before this, a retained COMPLETED PTT
 * result forced PTT on the next launch, so the temporary mode leaked
 * into exactly one extra launch and then disappeared once the result
 * was cleared -- the reported "PTT once, then call" race.
 *
 * Live work is never hijacked: an active PTT turn, a retry-pending
 * retained recording, an active call, and a pending auto-start keep
 * their mode. Recreation (rotation / cover resize) restores the mode
 * it had. A notification tap keeps the completed PTT view it points at.
 */
data class LaunchModeDecision(val mode: UiMode, val reason: String, val clearCompletedPtt: Boolean)

fun decideLaunchMode(
    fresh: Boolean,
    relaunch: Boolean,
    kind: String,
    current: UiMode,
    restored: UiMode?,
    lastMode: UiMode,
    ptt: PttProbeSnapshot,
    voiceActive: Boolean,
    autoPending: Boolean,
): LaunchModeDecision = when {
    ptt.active -> LaunchModeDecision(UiMode.PTT, "active-ptt-turn", false)
    ptt.phase == PttPhase.RETRY_PENDING -> LaunchModeDecision(UiMode.PTT, "retry-pending", false)
    voiceActive -> LaunchModeDecision(UiMode.CALL, "active-call", false)
    autoPending -> LaunchModeDecision(current, "auto-pending", false)
    !fresh && !relaunch -> LaunchModeDecision(restored ?: lastMode, "recreated", false)
    kind == "notification" && ptt.phase == PttPhase.COMPLETED ->
        LaunchModeDecision(UiMode.PTT, "notification-completed", false)
    else -> LaunchModeDecision(lastMode, "default-lastmode",
        ptt.phase in setOf(PttPhase.COMPLETED, PttPhase.FINISHED))
}
