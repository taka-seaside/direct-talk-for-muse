// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

enum class NotificationAction { EXTEND, MUTE, UNMUTE, STOP, CANCEL, QUIT, PTT_SPEAK_STOP }
data class NotificationUiState(val title: String, val text: String, val actions: List<NotificationAction>,
    val chronometer: Boolean, val publicVisibility: Boolean, val bigText: String? = null) {
    /** Reply body is private content: lock screen gets the public version only. */
    val privateContent get() = !bigText.isNullOrBlank()
    companion object {
        /** User-facing standby copy. Raw link/pairing diagnostics (profile
         * names, protocol steps, English state names) never reach the
         * notification; unknown combinations fall back to a plain label. */
        fun standbyLabel(link: String, pairing: String): String = when {
            pairing.startsWith("Failed") -> "ペアリングできませんでした"
            pairing in setOf("Starting", "Advertising", "Connected") -> "ペアリングの待ち受け中"
            "接続済み" in link -> "接続済み・待機中"
            "未ペアリング" in link -> "未ペアリング・初期設定が必要です"
            "失効" in link -> "ペアリングが失効しました"
            "再試行待機" in link -> "再接続を待っています"
            "接続エラー" in link -> "接続エラー・再接続できます"
            "操作失敗" in link -> "操作に失敗しました"
            "確認中" in link || "Refresh中" in link || "link.register中" in link -> "接続しています…"
            link == "停止" -> "停止中"
            else -> "待機中"
        }

        fun link(ptt: PttProbeSnapshot, paired: Boolean, connected: Boolean, now: Long,
            voice: VoiceSnapshot, voiceActive: Boolean, standby: String,
            replyText: String? = null): NotificationUiState {
            if (ptt.active || ptt.phase in setOf(PttPhase.RETRY_PENDING, PttPhase.COMPLETED)) {
                val ui = UiState.derive(UiInput(paired = paired, linkConnected = connected,
                    mode = UiMode.PTT, pttProbe = ptt, nowMs = now))
                return NotificationUiState("Direct Talk PTT", ui.capsuleText,
                    if (ptt.phase == PttPhase.SPEAKING) listOf(NotificationAction.PTT_SPEAK_STOP, NotificationAction.QUIT)
                    else listOf(NotificationAction.QUIT), false, true,
                    replyText?.takeIf { it.isNotBlank() })
            }
            return derive(voice, voiceActive, standby)
        }

        fun derive(s: VoiceSnapshot, active: Boolean, standby: String): NotificationUiState {
            val phase = if (active && s.phase == VoicePhase.IDLE) VoicePhase.CONNECTING else s.phase
            if (phase == VoicePhase.IDLE) return NotificationUiState("Direct Talk for Muse", standby, listOf(NotificationAction.QUIT), false, false)
            val state = when (phase) {
                VoicePhase.CONNECTING -> "接続中 ${s.connectStep}/4 ・ ${connectText(s.connectStep)}"
                VoicePhase.ENDING -> "終了処理中…"
                else -> if (s.warning) (if (s.muted) "ミュート中・" else "") + "あと${remainingSeconds(s.effectiveRemainingMs!!)}秒で終了します"
                    else (if (s.muted) "ミュート中・" else "") + when (phase) { VoicePhase.THINKING -> "考えています"; VoicePhase.SPEAKING -> "話しています"; else -> "聞き取り中" }
            }
            val remaining = if (phase == VoicePhase.LISTENING && !s.warning) s.effectiveRemainingMs?.let {
                val sec = remainingSeconds(it)
                when { it >= 60_000 -> "あと${(sec + 59) / 60}分"; it > 10_000 -> "あと${((sec + 9) / 10) * 10}秒"; else -> "あと${sec}秒" }
            } else null
            val actions = when (phase) {
                VoicePhase.CONNECTING -> listOf(NotificationAction.CANCEL)
                VoicePhase.ENDING -> emptyList()
                else -> listOfNotNull(if (s.canExtend) NotificationAction.EXTEND else null,
                    if (s.muted) NotificationAction.UNMUTE else NotificationAction.MUTE, NotificationAction.STOP)
            }
            return NotificationUiState("Direct Talk 通話中", listOfNotNull(state, remaining, if (s.routeBluetooth) "Bluetooth" else "本体").joinToString(" ・ "), actions, true, true)
        }
    }
}
