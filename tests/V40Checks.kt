// SPDX-License-Identifier: Apache-2.0
// v0.40: stock switch geometry (14dp pill track, thumb overhang) with
// the opaque ink/grey colours from v0.39.
package directtest

import java.io.File

private var count40 = 0
private fun check40(name: String, block: () -> Unit) { block(); count40++; println("PASS v40 $name") }
private fun expect40(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check40("track geometry matches stock switch_track_material") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        // 14dp-high pill, semicircle ends, 4dp end insets; total width 52dp.
        // v0.41 draws it centred in the bounds (see V41Checks).
        expect40("pillHeight = dp(context, 14)" in tokens)
        expect40("endInset = dp(context, 4)" in tokens)
        expect40("intrinsicW = dp(context, 52)" in tokens)
        // The fat v0.39 ellipse track is gone.
        expect40("dp(context, 52), dp(context, 32)" !in tokens)
        expect40("cornerRadius = dp(context, 16)" !in tokens)
    }
    check40("thumb overhangs track, opaque colours kept") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        expect40("diameter = dp(context, 24)" in tokens)
        expect40("SwitchTrackDrawable(context, ink)" in tokens && "alpha = 255" in tokens)
        expect40("#0A2A5E" in tokens && "#2A3F66" in tokens)
        expect40("#98A2B3" in tokens && "#C3CAD6" in tokens)
    }
    check40("all four switches share the style") {
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect40(main.split("UiTokens.applySwitchStyle(this)").size - 1 == 4)
        expect40("trackTintList" !in main && "thumbTintList" !in main)
    }
    check40("manifest version 42, 14 permissions") {
        val m = File("AndroidManifest.xml").readText()
        expect40("versionCode=\"42\"" in m && "versionName=\"0.42\"" in m)
        expect40(m.split("uses-permission").size - 1 == 14)
        expect40("direct-talk-v0.42.apk" in File("build.sh").readText())
    }
    println("V40 checks: $count40")
}
