// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import java.util.Locale

enum class VoicePhase { IDLE, CONNECTING, LISTENING, THINKING, SPEAKING, ENDING }
data class VoiceSnapshot(
    val phase: VoicePhase = VoicePhase.IDLE,
    val connectStep: Int = 1,
    val elapsedMs: Long = 0,
    val idleRemainingMs: Long? = null,
    val idleLimitMs: Long = 180_000,
    val overallRemainingMs: Long = 1_800_000,
    val muted: Boolean = false,
    val routeBluetooth: Boolean = false,
    val audioReady: Boolean = false,
    /** v0.31: the user spoke but no server signal has come back. */
    val replyStalled: Boolean = false,
) {
    val effectiveRemainingMs: Long? get() = idleRemainingMs?.let { minOf(it, overallRemainingMs).coerceAtLeast(0) }
    val warning get() = phase == VoicePhase.LISTENING && effectiveRemainingMs?.let { it <= 10_000 } == true
    val overallLimited get() = idleRemainingMs?.let { overallRemainingMs <= it } == true
    val canExtend get() = warning && !overallLimited && (idleRemainingMs ?: 0) > 0
}
/** Shared with the live service control; never starts a service or changes mute. */
data class VoiceExtendConditions(
    val voiceActive: Boolean, val quitting: Boolean, val destroyed: Boolean,
    val callStopRequested: Boolean, val snapshot: VoiceSnapshot?,
) {
    val allowed get() = !quitting && !destroyed && !callStopRequested && voiceActive && snapshot?.canExtend == true
}
enum class UiMode { CALL, PTT }
/** What tapping Settings does in the current state (v0.27). BLOCKED is the
 *  only greyed-out case: sending/reply/read-aloud, cleanup tails and pairing
 *  must not be cancelled from the settings entry. */
enum class SettingsAccess { OPEN, CANCEL_AUTO_AND_OPEN, END_CALL_AND_OPEN, CANCEL_PTT_RECORDING_AND_OPEN, BLOCKED }
enum class PttPrimaryAction { NONE, RECORD, STOP_SEND, RETRY, DISCARD, SPEAK_STOP }
enum class Surface { LIGHT, AURORA, AURORA_WARN, AURORA_MUTED }
enum class RingStyle { NONE, ARC, DASHED_SPIN, DASHED }
fun elapsedText(ms: Long): String { val s = ms.coerceAtLeast(0) / 1000; return String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60) }
fun remainingSeconds(ms: Long) = (ms.coerceAtLeast(0) / 1000 + if (ms.coerceAtLeast(0) % 1000 > 0) 1 else 0)
fun remainingText(ms: Long): String {
    val s = remainingSeconds(ms)
    return if (ms <= 10_000) "あと${s}秒" else String.format(Locale.ROOT, "あと%d:%02d", s / 60, s % 60)
}
/** Cover-screen / split / landscape windows get the compact main layout:
 *  no aux line, no diagnostic strip, end button always fully visible. */
fun isCompactMainLayout(widthDp: Int, heightDp: Int) = heightDp in 1..520
/** Layout tier from the actual window height, not the configuration height:
 *  on the Flip cover screen via MultiStar the configuration can still report
 *  the main display while the app window is much shorter (v0.19 field report:
 *  orb stayed small). 0=normal, 1=compact (<=520dp), 2=short (<=400dp,
 *  reduced fixed rows so the orb actually grows). Window size wins when
 *  measured; configuration is only the pre-layout fallback. */
fun mainLayoutTier(windowHeightDp: Int, configHeightDp: Int): Int {
    val h = if (windowHeightDp > 0) windowHeightDp else configHeightDp
    return when { h in 1..400 -> 2; h in 1..520 -> 1; else -> 0 }
}
fun connectText(step: Int) = listOf("接続先確認", "暗号化確立", "セッション開始", "音声経路準備")[step.coerceIn(1, 4) - 1]

data class UiInput(
    val paired: Boolean = false, val pairingActive: Boolean = false, val voiceActive: Boolean = false,
    val snapshot: VoiceSnapshot = VoiceSnapshot(), val mode: UiMode = UiMode.CALL,
    val autoMode: Boolean = false, val linkConnected: Boolean = false,
    val autoGrace: Boolean = false, val hasPendingRedial: Boolean = false,
    val pttProbe: PttProbeSnapshot = PttProbeSnapshot(), val nowMs: Long = 0, val compact: Boolean = false, val autoPending: Boolean = false,
)
data class UiState(
    val surface: Surface, val capsuleText: String, val metaText: String,
    val orbLabel: String, val orbSub: String, val orbEnabled: Boolean,
    val ringProgress: Float, val ringStyle: RingStyle, val breathing: Boolean,
    val auxText: String, val showExtend: Boolean, val endLabel: String, val endEnabled: Boolean,
    val settingsEnabled: Boolean, val autoSwitchEnabled: Boolean, val modeSwitchEnabled: Boolean,
    val modeSwitchVisible: Boolean, val autoHintText: String,
    val showPttDiscard: Boolean = false,
    val pttRecording: Boolean = false,
    val pttPrimaryAction: PttPrimaryAction = PttPrimaryAction.NONE,
    val settingsAccess: SettingsAccess = SettingsAccess.BLOCKED,

) {
    companion object {
        fun derive(i: UiInput): UiState {
            val s = i.snapshot
            val phase = if (s.phase == VoicePhase.ENDING) VoicePhase.ENDING else if (i.voiceActive && s.phase == VoicePhase.IDLE) VoicePhase.CONNECTING else s.phase
            if ((i.mode == UiMode.PTT || i.pttProbe.active) && phase == VoicePhase.IDLE && !i.autoGrace) return pttState(i)
            val busy = i.voiceActive || phase != VoicePhase.IDLE || i.pairingActive || i.autoGrace || i.autoPending
            val inCall = phase != VoicePhase.IDLE
            val warning = s.warning && phase == VoicePhase.LISTENING
            val remaining = s.effectiveRemainingMs
            val route = if (s.routeBluetooth) "Bluetooth" else "本体"
            val prefix = if (s.muted) "ミュート中 ${elapsedText(s.elapsedMs)} ・ " else "通話中 ${elapsedText(s.elapsedMs)} ・ "
            val capsule = when {
                i.autoGrace -> if (i.mode == UiMode.PTT) "自動録音を開始します…" else "自動接続中…"
                phase == VoicePhase.ENDING -> "終了処理中（cleanup）…"
                phase == VoicePhase.CONNECTING -> "接続中 ${s.connectStep}/4 ・ ${connectText(s.connectStep)}"
                warning -> (if (s.muted) "ミュート中・" else "") + "あと${remainingSeconds(remaining!!)}秒で終了します"
                phase == VoicePhase.SPEAKING -> prefix + "話しています"
                phase == VoicePhase.THINKING -> prefix + "考えています"
                s.replyStalled && phase == VoicePhase.LISTENING -> prefix + "応答が返ってきていません"
                phase == VoicePhase.LISTENING -> prefix + if (s.muted) "聞き取り停止中" else "聞き取り中"
                else -> "通話待機 ・ ${if (i.paired) "接続準備OK" else "初期設定が必要"}"
            }
            val label = when {
                i.autoGrace -> "待機へ"
                phase == VoicePhase.ENDING -> "終了処理中"
                phase == VoicePhase.CONNECTING -> "接続中 ${s.connectStep}/4"
                inCall -> if (s.muted) "ミュート解除" else "ミュートする"
                else -> "通話開始"
            }
            val aux = when {
                i.autoGrace -> "タップで待機へ"
                warning && s.overallLimited -> "まもなく上限で終了します"
                phase == VoicePhase.SPEAKING -> if (s.muted) "ミュート解除で割り込めます" else "喋ると割り込めます"
                phase == VoicePhase.THINKING -> if (s.muted) "マイクをミュートしています" else "発話できます（マイク開放中）"
                s.replyStalled && phase == VoicePhase.LISTENING -> "もう一度話すか、終了してかけ直してください"
                phase == VoicePhase.LISTENING -> if (s.muted) "ミュート中も無言タイマーは進みます" else "そのまま話しかけてください"
                phase == VoicePhase.CONNECTING -> "接続を準備しています"
                phase == VoicePhase.ENDING -> "音声経路を解放しています"
                else -> "タップして通話をはじめる"
            }
            val settingsAccess = when {
                i.pairingActive || phase == VoicePhase.ENDING || i.pttProbe.active -> SettingsAccess.BLOCKED
                i.autoGrace || i.autoPending -> SettingsAccess.CANCEL_AUTO_AND_OPEN
                inCall -> SettingsAccess.END_CALL_AND_OPEN
                else -> SettingsAccess.OPEN
            }
            val surface = when {
                i.mode == UiMode.PTT && i.autoGrace -> Surface.LIGHT
                !busy -> Surface.LIGHT
                warning -> Surface.AURORA_WARN
                s.muted && phase != VoicePhase.ENDING && phase != VoicePhase.CONNECTING -> Surface.AURORA_MUTED
                else -> Surface.AURORA
            }
            return UiState(surface, capsule,
                // Elapsed time lives only in the capsule (v0.13); the meta line
                // names what the countdown is counting down to.
                if (inCall) route + (if (phase == VoicePhase.LISTENING) remaining?.let {
                    " ・ ${if (s.overallLimited) "通話上限まで" else "無言自動終話まで"} ${remainingText(it)}"
                }.orEmpty() else "")
                else if (i.linkConnected) "通常link 接続済み" else "通常link 待機",
                label, when { inCall -> route; i.autoGrace -> "自動開始の猶予"; i.paired -> "タップで開始"; else -> "初期設定が必要です" }, (i.autoGrace || (phase == VoicePhase.IDLE && i.mode == UiMode.CALL && i.paired && !i.pairingActive) || phase in listOf(VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)),
                when (phase) { VoicePhase.CONNECTING -> s.connectStep.coerceIn(1, 4) / 4f; VoicePhase.LISTENING -> ((remaining ?: 0).toFloat() / s.idleLimitMs.coerceAtLeast(1)).coerceIn(0f, 1f); else -> 1f },
                when { phase == VoicePhase.ENDING -> RingStyle.DASHED; phase == VoicePhase.CONNECTING -> RingStyle.ARC; s.muted && inCall -> RingStyle.DASHED; phase == VoicePhase.THINKING -> RingStyle.DASHED_SPIN; phase == VoicePhase.LISTENING || phase == VoicePhase.SPEAKING -> RingStyle.ARC; else -> RingStyle.NONE },
                phase == VoicePhase.THINKING && !s.muted, aux,
                s.canExtend,
                when { i.autoGrace -> "待機へ"; inCall && i.autoMode -> "通話終了（自動で閉じる）"; phase == VoicePhase.CONNECTING -> "中止して終了"; phase == VoicePhase.ENDING -> "終了処理中…"; warning -> "今すぐ終了"; inCall -> "通話終了"; else -> "終了（画面を閉じる）" },
                phase != VoicePhase.ENDING, settingsAccess != SettingsAccess.BLOCKED,
                // v0.13: the auto toggle stays operable during a call so auto-close
                // can be turned off before hangup. Grace, pairing and ENDING stay
                // locked for the toggle; settings itself follows settingsAccess.
                !i.pairingActive && !i.autoGrace && !i.autoPending && phase != VoicePhase.ENDING,
                !busy, !inCall && !i.autoGrace,
                when {
                    phase == VoicePhase.ENDING -> "終了処理中…"
                    inCall && i.autoMode -> "終話後に自動で閉じる（設定を開くと終了して閉じない）"
                    inCall -> "設定を開くと通話を終了します"
                    i.autoMode -> if (i.mode == UiMode.PTT) "起動で即PTT録音 → 読み上げ後に自動で閉じる" else "起動で即通話 → 終話後に自動で閉じる"
                    else -> "手動開始 → 終了後も待機画面を維持"
                }, settingsAccess = settingsAccess)
        }

        private fun pttState(i: UiInput): UiState {
            val p = i.pttProbe
            val d = p.diagnostics
            val ready = i.paired && i.linkConnected && !i.pairingActive
            val busy = p.active || i.pairingActive || i.autoPending
            val summary = "返信 ${d.replyMessages}件・${d.replyChars}文字・${String.format(Locale.ROOT, "%.1f", d.totalMs / 1000.0)}秒"
            val resultText = when (p.result) {
                gg.neighbor.musedive.core.link.PttResult.OK_REPLY -> if (d.replyChars > 0) "返信が届きました" else "返信本文がありません。チャットを確認してください"
                gg.neighbor.musedive.core.link.PttResult.PARTIAL_TIMEOUT, gg.neighbor.musedive.core.link.PttResult.PARTIAL_STREAM -> "一部受信"
                gg.neighbor.musedive.core.link.PttResult.LINK_LOST -> "接続が切れました。チャットを確認してください"
                gg.neighbor.musedive.core.link.PttResult.SEND_UNKNOWN -> "送信できたか不明です"
                gg.neighbor.musedive.core.link.PttResult.SEND_REJECTED -> if (d.ackStatus in listOf(408, 429) || (d.ackStatus ?: 0) >= 500) "送信が拒否されました（一時的）" else "送信が拒否されました（形式・サイズ等）"
                gg.neighbor.musedive.core.link.PttResult.SUBSCRIBE_REJECTED, gg.neighbor.musedive.core.link.PttResult.SUBSCRIBE_TIMEOUT -> "接続できていません（未送信）"
                gg.neighbor.musedive.core.link.PttResult.CANCELLED -> "中止しました。チャットを確認してください"
                else -> "返信が来ませんでした。チャットを確認してください"
            }
            val speaking = p.phase == PttPhase.SPEAKING
            val recording = p.phase == PttPhase.RECORDING
            val preparing = p.phase == PttPhase.PREPARING_BT
            val retry = p.phase == PttPhase.RETRY_PENDING
            val permanent = retry && p.result == gg.neighbor.musedive.core.link.PttResult.SEND_REJECTED &&
                d.ackStatus in 400..499 && d.ackStatus !in listOf(408, 429)
            val waiting = p.phase in listOf(PttPhase.WAITING, PttPhase.WAITING_REPLY)
            val remaining = 55_000L - p.recording.durationMs
            val recordText = when (p.recording.recordOutcome) {
                gg.neighbor.musedive.core.link.RecordOutcome.TOO_SHORT -> "短すぎます"
                gg.neighbor.musedive.core.link.RecordOutcome.SILENT -> "音が入っていません"
                gg.neighbor.musedive.core.link.RecordOutcome.CANCELED -> "キャンセルしました"
                gg.neighbor.musedive.core.link.RecordOutcome.ABORTED -> "録音できませんでした"
                else -> "PTT待機"
            }
            val capsule = when {
                speaking -> "読み上げ中"
                p.phase == PttPhase.CANCELLING -> "中止中…"
                preparing -> if (p.recording.requestedRoute == gg.neighbor.musedive.core.link.PttRoute.BLUETOOTH)
                    "BT接続中…" + if (p.recording.btAcquireMs >= 1_000) "（${p.recording.btAcquireMs / 1_000}秒）" else ""
                    else "録音準備中…"
                recording -> "PTT録音中 ・ ${elapsedText(p.recording.durationMs)}" + if (remaining <= 5_000) " ・ あと${remainingSeconds(remaining)}秒" else ""
                p.phase in listOf(PttPhase.SUBSCRIBING, PttPhase.SENDING) -> "送信中… (${p.pendingWavBytes / 1024} KB)"
                waiting -> "${p.progressText} ・ ${elapsedText(p.elapsedMs)}"
                retry -> if (p.retryMayDuplicate) "送信できたか不明です"
                    else if (p.result == gg.neighbor.musedive.core.link.PttResult.LINK_LOST) "接続できていません（未送信）" else resultText
                !ready -> "PTT未接続"
                p.speechNotice == gg.neighbor.musedive.core.tts.SpeechNotice.UNAVAILABLE -> if (p.speech.availability == gg.neighbor.musedive.core.tts.TtsAvailability.MISSING_JAPANESE_DATA) "完了・日本語音声データが必要です" else "完了・読み上げを利用できません"
                p.speechNotice == gg.neighbor.musedive.core.tts.SpeechNotice.FAILED -> "完了・読み上げに失敗しました"
                p.result != null -> resultText
                else -> recordText
            }
            val route = when (p.recording.actualRoute) {
                gg.neighbor.musedive.core.link.PttRoute.BLUETOOTH -> "Bluetooth"
                gg.neighbor.musedive.core.link.PttRoute.BODY -> if (p.recording.requestedRoute == gg.neighbor.musedive.core.link.PttRoute.BLUETOOTH) "本体（BTからフォールバック）" else "本体"
                else -> "録音経路を確認中"
            }
            val aux = when {
                p.recording.stopReason == gg.neighbor.musedive.core.link.StopReason.NO_SPEECH_AUTO_CANCEL -> "発話がなかったため自動録音を取り消しました"
                speaking -> "読み上げ中です。タップで止められます"
                p.retryMayDuplicate -> "再送すると二重投稿になる場合があります。メインchatで確認してください"
                permanent -> "この音声は送信できませんでした。破棄して録り直してください"
                retry && p.result == gg.neighbor.musedive.core.link.PttResult.SEND_REJECTED -> "送信が拒否されました。再送する／破棄する"
                retry -> "未送信の音声を保持しています。再送する／破棄する"
                recording -> "話し終わると自動で送信します"
                preparing -> "準備後に合図します。終了で中止できます"
                p.active -> if (waiting) p.progressText else "送信 ${d.sentChunks}/${d.totalChunks}チャンク"
                !ready -> "通常link未接続のため実行できません" + if (p.result != null) " ・ $summary" else ""
                p.result != null -> "$summary ・ ${pttResultLabel(p.result)}"
                else -> "タップで録音し、もう一度タップでメインchatへ送信します"
            }
            val settingsAccess = when {
                i.pairingActive -> SettingsAccess.BLOCKED
                recording || preparing -> SettingsAccess.CANCEL_PTT_RECORDING_AND_OPEN
                p.active -> SettingsAccess.BLOCKED
                i.autoPending -> SettingsAccess.CANCEL_AUTO_AND_OPEN
                else -> SettingsAccess.OPEN
            }
            return UiState(Surface.LIGHT, capsule,
                if (p.active || p.result != null) "イベント${d.eventCount}・返信${d.replyChars}文字"
                    else if (i.linkConnected) "通常link 接続済み" else "通常link 待機",
                when { speaking -> "読み上げを止める"; recording -> "送信 / 停止"; preparing -> "準備中"; retry -> if (permanent) "破棄する" else "再送する"; p.active -> if (waiting) "返信待ち" else "送信中"; else -> "録音" },
                when { recording -> route; speaking -> "タップで停止"; retry -> "保持中の音声"; preparing -> route; p.active -> "お待ちください"; !ready -> "接続待ち"; p.result != null -> "もう一度録音"; else -> "タップで録音" },
                !i.pairingActive && (speaking || recording || retry || (!p.active && ready && i.nowMs >= p.retryAfterMs)),
                if (recording) (p.recording.durationMs / 55_000f).coerceIn(0f, 1f) else 1f,
                if (recording) RingStyle.ARC else if (p.active) RingStyle.DASHED_SPIN else RingStyle.NONE, false,
                aux, false, if (p.active) "終了（中止して閉じる）" else "終了（画面を閉じる）", true,
                settingsAccess != SettingsAccess.BLOCKED, !busy, !busy, true,
                if (i.autoMode) "起動で即PTT録音 → 読み上げ後に自動で閉じる" else "手動開始 → 終了後も待機画面を維持",
                showPttDiscard = retry && !permanent, pttRecording = recording,
                pttPrimaryAction = when {
                    speaking -> PttPrimaryAction.SPEAK_STOP
                    recording -> PttPrimaryAction.STOP_SEND
                    permanent -> PttPrimaryAction.DISCARD
                    retry -> PttPrimaryAction.RETRY
                    p.active -> PttPrimaryAction.NONE
                    else -> PttPrimaryAction.RECORD
                }, settingsAccess = settingsAccess)
        }
    }
}

fun pttResultLabel(result: gg.neighbor.musedive.core.link.PttResult): String = when (result) {
    gg.neighbor.musedive.core.link.PttResult.OK_REPLY -> "返信あり"
    gg.neighbor.musedive.core.link.PttResult.OK_EMPTY -> "本文なし"
    gg.neighbor.musedive.core.link.PttResult.PARTIAL_TIMEOUT, gg.neighbor.musedive.core.link.PttResult.NO_REPLY_TIMEOUT -> "期限"
    gg.neighbor.musedive.core.link.PttResult.PARTIAL_STREAM, gg.neighbor.musedive.core.link.PttResult.NO_REPLY_STREAM -> "購読終了"
    gg.neighbor.musedive.core.link.PttResult.SUBSCRIBE_REJECTED -> "購読拒否"
    gg.neighbor.musedive.core.link.PttResult.SUBSCRIBE_TIMEOUT -> "購読期限"
    gg.neighbor.musedive.core.link.PttResult.SEND_REJECTED -> "送信拒否"
    gg.neighbor.musedive.core.link.PttResult.SEND_UNKNOWN -> "送信不明"
    gg.neighbor.musedive.core.link.PttResult.ACK_INVALID -> "ack不正"
    gg.neighbor.musedive.core.link.PttResult.LINK_LOST -> "切断"
    gg.neighbor.musedive.core.link.PttResult.BOUNDS -> "上限"
    gg.neighbor.musedive.core.link.PttResult.CANCELLED -> "中止"
    gg.neighbor.musedive.core.link.PttResult.INTERNAL -> "内部"
}
