// SPDX-License-Identifier: Apache-2.0
// v0.41: switch track ends are semicircles again. Switch passes the full
// switch bounds to the track, so the v0.40 inset shape stretched to thumb
// height and its 7dp corners read as a square-cut frame on device.
package directtest

import java.io.File

private var count41 = 0
private fun check41(name: String, block: () -> Unit) { block(); count41++; println("PASS v41 $name") }
private fun expect41(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check41("track pill is centred, height fixed at 14dp") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        expect41("class SwitchTrackDrawable" in tokens)
        expect41("pillHeight = dp(context, 14)" in tokens)
        expect41("val height = minOf(pillHeight, b.height().toFloat())" in tokens)
        expect41("b.exactCenterY() - height / 2f" in tokens)
        // End radius is half the pill height: true semicircles.
        expect41("drawRoundRect(rect, height / 2f, height / 2f, paint)" in tokens)
        // The stretching inset shape is gone.
        expect41("InsetDrawable" !in tokens)
    }
    check41("thumb overhangs pill ends, not clipped flush") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        // Zero track padding keeps the full thumb scroll range, so the
        // thumb extends past the 4dp-inset pill ends like the stock switch.
        expect41("padding.set(0, 0, 0, 0); return false" in tokens)
        expect41("endInset = dp(context, 4)" in tokens)
        expect41("intrinsicW = dp(context, 52)" in tokens)
    }
    check41("thumb is a fixed 24dp circle") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        expect41("class SwitchThumbDrawable" in tokens)
        expect41("diameter = dp(context, 24)" in tokens)
        expect41("drawCircle(cx, cy, d / 2f, fill)" in tokens)
    }
    check41("opaque colours kept, all four switches share the style") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        expect41("#111318" in tokens && "#2A2F3A" in tokens)
        expect41("#98A2B3" in tokens && "#C3CAD6" in tokens)
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect41(main.split("UiTokens.applySwitchStyle(this)").size - 1 == 4)
    }
    check41("manifest version 41, 14 permissions") {
        val m = File("AndroidManifest.xml").readText()
        expect41("versionCode=\"41\"" in m && "versionName=\"0.41\"" in m)
        expect41(m.split("uses-permission").size - 1 == 14)
        expect41("direct-talk-v0.41.apk" in File("build.sh").readText())
    }
    println("V41 checks: $count41")
}
