// SPDX-License-Identifier: Apache-2.0
package directtest

import java.io.File

private var count26 = 0
private fun check26(name: String, block: () -> Unit) { block(); count26++; println("PASS v26 $name") }
private fun expect26(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
    val views = File("src/gg/neighbor/musedive/views/CallViews.kt").readText()
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    check26("orb gradient is opaque") { expect26("paint.alpha = 255" in views && "UiTokens.orbLightTop to UiTokens.ink" in views) }
    check26("switch off track is visible") { expect26("switchOffTrack" in tokens && activity.countOccurrences26("UiTokens.applySwitchStyle(this)") == 4) }
    check26("quiet borders are visible") { expect26("#33111318" in tokens && "#D8A0A6" in tokens) }
    check26("secondary text is darker") { expect26("#596273" in tokens) }
    check26("version owners") {
        expect26("versionCode=\"42\"" in File("AndroidManifest.xml").readText())
        expect26("direct-talk-v0.42.apk" in File("build.sh").readText())
    }
    println("V26Checks: $count26 PASS")
}

private fun String.countOccurrences26(needle: String): Int {
    var count = 0
    var index = 0
    while (true) {
        index = indexOf(needle, index)
        if (index < 0) return count
        count++
        index += needle.length
    }
}
