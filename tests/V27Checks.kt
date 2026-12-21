// SPDX-License-Identifier: Apache-2.0
// v0.27: Settings is reachable from standby, call and PTT recording by
// cancelling the current state; only states whose cancellation would lose
// sent audio, a reply, read-aloud, cleanup or pairing stay greyed out.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count27 = 0
private fun check27(name: String, block: () -> Unit) { block(); count27++; println("PASS v27 $name") }
private fun expect27(value: Boolean) { if (!value) error("expectation failed") }
private fun call27(phase: VoicePhase, auto: Boolean = false) = UiState.derive(UiInput(
    paired = true, voiceActive = phase != VoicePhase.IDLE,
    snapshot = VoiceSnapshot(phase = phase, idleRemainingMs = 60_000), autoMode = auto))
private fun ptt27(phase: PttPhase, autoPending: Boolean = false) = UiState.derive(UiInput(
    paired = true, linkConnected = true, mode = UiMode.PTT,
    pttProbe = PttProbeSnapshot(phase), autoPending = autoPending))

fun main() {
    check27("standby opens settings directly in both modes") {
        for (mode in UiMode.entries) {
            val u = UiState.derive(UiInput(paired = true, linkConnected = true, mode = mode))
            expect27(u.settingsAccess == SettingsAccess.OPEN && u.settingsEnabled)
        }
    }
    check27("call phases end the call to open settings") {
        for (phase in listOf(VoicePhase.CONNECTING, VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)) {
            val u = call27(phase, auto = true)
            expect27(u.settingsAccess == SettingsAccess.END_CALL_AND_OPEN && u.settingsEnabled)
        }
        val bridged = UiState.derive(UiInput(paired = true, voiceActive = true))
        expect27(bridged.settingsAccess == SettingsAccess.END_CALL_AND_OPEN)
    }
    check27("ending and pairing stay greyed out") {
        expect27(call27(VoicePhase.ENDING).settingsAccess == SettingsAccess.BLOCKED)
        expect27(!call27(VoicePhase.ENDING).settingsEnabled)
        expect27(UiState.derive(UiInput(paired = true, pairingActive = true)).settingsAccess == SettingsAccess.BLOCKED)
        expect27(UiState.derive(UiInput(paired = true, pairingActive = true, mode = UiMode.PTT)).settingsAccess == SettingsAccess.BLOCKED)
    }
    check27("auto grace and pending cancel to open settings") {
        for (mode in UiMode.entries) {
            expect27(UiState.derive(UiInput(paired = true, mode = mode, autoMode = true, autoGrace = true))
                .settingsAccess == SettingsAccess.CANCEL_AUTO_AND_OPEN)
            expect27(UiState.derive(UiInput(paired = true, mode = mode, autoMode = true, autoPending = true))
                .settingsAccess == SettingsAccess.CANCEL_AUTO_AND_OPEN)
        }
    }
    check27("ptt recording discards to open settings") {
        for (phase in listOf(PttPhase.PREPARING_BT, PttPhase.RECORDING)) {
            val u = ptt27(phase)
            expect27(u.settingsAccess == SettingsAccess.CANCEL_PTT_RECORDING_AND_OPEN && u.settingsEnabled)
        }
    }
    check27("ptt sending reply read-aloud and cancelling stay greyed out") {
        for (phase in listOf(PttPhase.SUBSCRIBING, PttPhase.SENDING, PttPhase.WAITING,
            PttPhase.WAITING_REPLY, PttPhase.SPEAKING, PttPhase.CANCELLING)) {
            val u = ptt27(phase)
            expect27(u.settingsAccess == SettingsAccess.BLOCKED && !u.settingsEnabled)
        }
    }
    check27("ptt idle completed and retry-pending open without discarding") {
        for (phase in listOf(PttPhase.IDLE, PttPhase.FINISHED, PttPhase.COMPLETED, PttPhase.RETRY_PENDING)) {
            val u = ptt27(phase)
            expect27(u.settingsAccess == SettingsAccess.OPEN && u.settingsEnabled)
        }
    }
    check27("settings cancel suppresses auto-close and re-arms next call") {
        val a = AutoCallController()
        a.observe(VoiceSnapshot(phase = VoicePhase.CONNECTING), true, true)
        a.observe(VoiceSnapshot(phase = VoicePhase.LISTENING, audioReady = true), true, true)
        a.suppressAutoClose()
        a.observe(VoiceSnapshot(phase = VoicePhase.ENDING, audioReady = true), true, true)
        expect27(!a.observe(VoiceSnapshot(), true, true))
        a.observe(VoiceSnapshot(phase = VoicePhase.CONNECTING), true, true)
        a.observe(VoiceSnapshot(phase = VoicePhase.LISTENING, audioReady = true), true, true)
        a.observe(VoiceSnapshot(phase = VoicePhase.ENDING, audioReady = true), true, true)
        expect27(a.observe(VoiceSnapshot(), true, true))
    }
    check27("activity wiring confirms before ending or discarding") {
        val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect27("通話を終了して設定を開きますか？" in activity && "録音を破棄して設定を開きますか？" in activity)
        expect27("action(MuseLinkService.VOICE_STOP)" in activity && "action(MuseLinkService.PTT_PROBE_CANCEL)" in activity)
        expect27("auto.suppressAutoClose(); autoPtt.clear()" in activity)
        val open = activity.substringAfter("private fun openSettings()").substringBefore("private fun buildSettings()")
        expect27(open.indexOf("if (keyguard.isKeyguardLocked)") < open.indexOf("AlertDialog.Builder"))
        expect27("if (!keyguard.isKeyguardLocked) openSettings()" in open)
    }
    check27("settings button is ink-edged when enabled and grey when blocked") {
        val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect27("settingsLight -> UiTokens.ink" in activity && "strokeDp = 1" in activity && "strokeDp = if" !in activity)
        expect27("settings.alpha = if (state.settingsEnabled) 1f else 0.55f" in activity)
        expect27("設定（通話を終了して開く）" in activity && "設定（録音を破棄して開く）" in activity)
        expect27("diagnosticMore.isEnabled = state.settingsAccess == SettingsAccess.OPEN" in activity)
    }
    check27("fallback observation is recorded") {
        // Development log is not part of the public repository; check only when present.
        val listFile = File("UI-FIX-LIST-2026-12-20.md")
        expect27(!listFile.exists() || "19:11ごろ、続けてPTTを起動した際に本体マイクへフォールバック" in listFile.readText())
    }
    check27("version owners") {
        expect27("versionCode=\"41\"" in File("AndroidManifest.xml").readText())
        expect27("direct-talk-v0.41.apk" in File("build.sh").readText())
    }
    println("V27Checks: $count27 PASS")
}
