// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import gg.neighbor.musedive.core.link.*

enum class PttPhase { IDLE, SUBSCRIBING, SENDING, WAITING, CANCELLING, FINISHED, PREPARING_BT, RECORDING, WAITING_REPLY, SPEAKING, COMPLETED, RETRY_PENDING }
/** Shared by the Service's preflight and serialized execution check. */
data class PttStartConditions(
    val paired: Boolean, val linkConnected: Boolean, val registered: Boolean,
    val voiceBusy: Boolean, val pairing: Boolean, val probeBusy: Boolean,
    val autoGrace: Boolean, val coolingDown: Boolean,
) {
    val allowed get() = paired && linkConnected && registered && !voiceBusy && !pairing &&
        !probeBusy && !autoGrace && !coolingDown
}
data class PttProbeSnapshot(
    val phase: PttPhase = PttPhase.IDLE,
    val elapsedMs: Long = 0,
    val result: PttResult? = null,
    val diagnostics: PttDiagnostics = PttDiagnostics(),
    val retryAfterMs: Long = 0,
    val sessionId: Long = 0,
    val recording: RecordingDiagnostics = RecordingDiagnostics(),
    val hasPendingWav: Boolean = false,
    val pendingWavBytes: Int = 0,
    val retryCount: Int = 0,
    val pendingUntilMs: Long = 0,
    val speech: gg.neighbor.musedive.core.tts.TtsDiagnostics = gg.neighbor.musedive.core.tts.TtsDiagnostics(),
    val speechNotice: gg.neighbor.musedive.core.tts.SpeechNotice = gg.neighbor.musedive.core.tts.SpeechNotice.NONE,

    val automatic: Boolean = false,
    val completedInForeground: Boolean = false,
) {
    val active get() = phase !in setOf(PttPhase.IDLE, PttPhase.FINISHED, PttPhase.COMPLETED, PttPhase.RETRY_PENDING)
    val retryMayDuplicate get() = phase == PttPhase.RETRY_PENDING && result != PttResult.SEND_REJECTED &&
        (result == PttResult.SEND_UNKNOWN || diagnostics.subscribeStatus in 200..299 || diagnostics.totalChunks > 0)
    val progressText: String get() = when (phase) {
        PttPhase.SUBSCRIBING -> "購読中"
        PttPhase.SENDING -> "送信中"
        PttPhase.SPEAKING -> "読み上げ中"
        PttPhase.CANCELLING -> "中止中…"
        PttPhase.WAITING, PttPhase.WAITING_REPLY -> when (diagnostics.activity) {
            PttActivity.thinking, PttActivity.planning -> "考えています"
            PttActivity.working, PttActivity.researching, PttActivity.executing, PttActivity.processing -> "作業中"
            PttActivity.responding, PttActivity.generating, PttActivity.speaking -> "返信生成中"
            else -> "返信待ち"
        }
        else -> ""
    }
}
