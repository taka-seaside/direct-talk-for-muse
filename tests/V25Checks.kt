// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count = 0
private fun check(name: String, block: () -> Unit) { block(); count++; println("PASS v25 $name") }
private fun expect(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
    val views = File("src/gg/neighbor/musedive/views/CallViews.kt").readText()
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    check("single quiet accent") { expect("val accentColor" in tokens && "val live = accentColor" in tokens && "val cobalt = accentColor" in tokens) }
    check("no bright violet cyan") { expect("#6366F1" !in tokens && "#38BDF8" !in tokens && "#10B981" !in tokens) }
    check("segmented mode row") { expect("UiTokens.track" in activity && "button.alpha = 1f" in activity && ".45f; call.alpha" !in activity) }
    check("end button outline") { expect("UiTokens.transparent, if (light) UiTokens.redLight" in views) }
    check("end tap height kept") { expect("minHeight = UiTokens.dp(context, 56)" in views) }
    check("switch quiet tint") { expect("UiTokens.applySwitchStyle(this)" in activity) }
    check("call idle sub") { expect(UiState.derive(UiInput(paired = true)).orbSub == "タップで開始") }
    check("call unpaired sub") { expect(UiState.derive(UiInput()).orbSub == "初期設定が必要です") }
    check("ptt idle sub") { expect(UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT)).orbSub == "タップで録音") }
    check("ptt waiting sub") { expect(UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT, pttProbe = PttProbeSnapshot(PttPhase.WAITING_REPLY))).orbSub == "お待ちください") }
    check("ptt speaking sub") { expect(UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT, pttProbe = PttProbeSnapshot(PttPhase.SPEAKING))).orbSub == "タップで停止") }
    check("onboarding progress and hero") { expect("repeat(5)" in activity && "GradientDrawable.Orientation.TL_BR" in activity) }
    check("no app name repetition") { expect("Direct Talk" !in File("src/gg/neighbor/musedive/core/ui/UiState.kt").readText()) }
    println("V25Checks: $count PASS")
}
