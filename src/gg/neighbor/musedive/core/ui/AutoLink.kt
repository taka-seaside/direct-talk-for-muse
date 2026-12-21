// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

enum class AutoLinkResult {
    STARTED, ALREADY_RUNNING, SKIP_UNPAIRED, SKIP_NO_PERM, SKIP_AUTO_CALL, SKIP_CLEANUP,
    SKIP_RECREATE, SKIP_FINISHING, SKIP_ENTRY, SKIP_PAIRING, FGS_BLOCKED,
}
data class AutoLinkConditions(
    val paired: Boolean, val notifications: Boolean, val autoCall: Boolean = false,
    val cleanup: Boolean = false, val recreated: Boolean = false, val finishing: Boolean = false,
    val allowedEntry: Boolean = true, val pairing: Boolean = false, val running: Boolean = false,
) {
    fun skip(): AutoLinkResult? = when {
        recreated -> AutoLinkResult.SKIP_RECREATE
        finishing -> AutoLinkResult.SKIP_FINISHING
        !allowedEntry -> AutoLinkResult.SKIP_ENTRY
        pairing -> AutoLinkResult.SKIP_PAIRING
        !paired -> AutoLinkResult.SKIP_UNPAIRED
        !notifications -> AutoLinkResult.SKIP_NO_PERM
        cleanup -> AutoLinkResult.SKIP_CLEANUP
        autoCall -> AutoLinkResult.SKIP_AUTO_CALL
        running -> AutoLinkResult.ALREADY_RUNNING
        else -> null
    }
}
/** An independent decision; never mutates AutoCallController, its diagnostics or cleanup state. */
fun connectNormalLink(c: AutoLinkConditions, start: () -> Boolean): AutoLinkResult = c.skip() ?: try {
    if (start()) AutoLinkResult.STARTED else AutoLinkResult.FGS_BLOCKED
} catch (_: RuntimeException) { AutoLinkResult.FGS_BLOCKED }

fun pttForegroundMedia(phase: PttPhase) = phase in setOf(PttPhase.PREPARING_BT, PttPhase.RECORDING,
    PttPhase.SUBSCRIBING, PttPhase.SENDING, PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING)
