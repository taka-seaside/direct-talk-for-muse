// SPDX-License-Identifier: Apache-2.0
// v0.39: assistant role request feedback/fallback, opaque switch drawables.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count39 = 0
private fun check39(name: String, block: () -> Unit) { block(); count39++; println("PASS v39 $name") }
private fun expect39(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check39("role result classification") {
        expect39(classifyAssistantRoleResult(true, 10) == AssistantRoleResult.GRANTED)
        expect39(classifyAssistantRoleResult(true, 5000) == AssistantRoleResult.GRANTED)
        expect39(classifyAssistantRoleResult(false, 0) == AssistantRoleResult.IMMEDIATE_CANCEL)
        expect39(classifyAssistantRoleResult(false, 1199) == AssistantRoleResult.IMMEDIATE_CANCEL)
        expect39(classifyAssistantRoleResult(false, 1200) == AssistantRoleResult.CANCELED)
        expect39(classifyAssistantRoleResult(false, 60000) == AssistantRoleResult.CANCELED)
    }
    check39("role result labels fixed") {
        expect39(assistantRoleResultLabel(AssistantRoleResult.GRANTED) == "granted")
        expect39(assistantRoleResultLabel(AssistantRoleResult.IMMEDIATE_CANCEL) == "immediate-cancel")
        expect39(assistantRoleResultLabel(AssistantRoleResult.CANCELED) == "canceled")
    }
    check39("role request logs and falls back with fixed wording") {
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect39("role-request route=request-role result=" in main)
        expect39("assistantRoleSettingsFallback(\"immediate-cancel\")" in main)
        expect39("assistantRoleSettingsFallback(\"launch-failed\")" in main)
        expect39("ACTION_MANAGE_DEFAULT_APPS_SETTINGS" in main)
        expect39("デジタルアシストアプリ" in main)
        expect39("classifyAssistantRoleResult(held, elapsed)" in main)
    }
    check39("switch drawables opaque ink grey white, all four switches") {
        val tokens = File("src/gg/neighbor/musedive/views/UiTokens.kt").readText()
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect39("fun switchTrackDrawable(context: Context)" in tokens)
        expect39("fun switchThumbDrawable(context: Context)" in tokens)
        expect39("SwitchTrackDrawable(context, ink)" in tokens && "alpha = 255" in tokens)
        expect39("trackTintList" !in main && "thumbTintList" !in main)
        expect39(main.split("UiTokens.applySwitchStyle(this)").size - 1 == 4)
    }
    check39("manifest version 39, 14 permissions") {
        val m = File("AndroidManifest.xml").readText()
        expect39("versionCode=\"42\"" in m && "versionName=\"0.42\"" in m)
        expect39(m.split("uses-permission").size - 1 == 14)
        expect39("direct-talk-v0.42.apk" in File("build.sh").readText())
    }
    println("V39 checks: $count39")
}
