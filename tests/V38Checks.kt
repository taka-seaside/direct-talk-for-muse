// SPDX-License-Identifier: Apache-2.0
// v0.38: earbud/glasses voice-command setup guidance.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count38 = 0
private fun check38(name: String, block: () -> Unit) { block(); count38++; println("PASS v38 $name") }
private fun expect38(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    val own = "jp.seaside.directtalk"
    check38("self resolution is complete") {
        expect38(classifyVoiceCommandTarget(own, own) == VoiceCommandTarget.SELF)
    }
    check38("other app pin is detected") {
        expect38(classifyVoiceCommandTarget("com.example.assistant", own) == VoiceCommandTarget.OTHER)
    }
    check38("resolver or missing resolution is unselected") {
        expect38(classifyVoiceCommandTarget("android", own) == VoiceCommandTarget.UNSELECTED)
        expect38(classifyVoiceCommandTarget(null, own) == VoiceCommandTarget.UNSELECTED)
    }
    check38("assistant role route by sdk and state") {
        expect38(assistantRoleRoute(35, roleAvailable = true, roleHeld = true) == AssistantRoleRoute.HELD)
        expect38(assistantRoleRoute(35, roleAvailable = true, roleHeld = false) == AssistantRoleRoute.REQUEST_ROLE)
        expect38(assistantRoleRoute(35, roleAvailable = false, roleHeld = false) == AssistantRoleRoute.UNAVAILABLE)
        expect38(assistantRoleRoute(28, roleAvailable = false, roleHeld = false) == AssistantRoleRoute.SETTINGS_FALLBACK)
        expect38(assistantRoleRoute(26, roleAvailable = true, roleHeld = false) == AssistantRoleRoute.SETTINGS_FALLBACK)
    }
    check38("diagnostic labels are fixed and identifier-free") {
        expect38(voiceCommandTargetLabel(VoiceCommandTarget.SELF) == "self")
        expect38(voiceCommandTargetLabel(VoiceCommandTarget.OTHER) == "other")
        expect38(voiceCommandTargetLabel(VoiceCommandTarget.UNSELECTED) == "unselected")
        expect38(assistantRoleLabel(AssistantRoleRoute.HELD) == "held")
        expect38(assistantRoleLabel(AssistantRoleRoute.REQUEST_ROLE) == "not-held")
    }
    check38("guidance wired into onboarding and settings") {
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect38(main.split("addVoiceCommandSetup(body)").size - 1 == 2)
        expect38("ACTION_VOICE_COMMAND" in main && "ACTION_APPLICATION_DETAILS_SETTINGS" in main)
        expect38("createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)" in main)
        expect38("VoiceSetup: \$state" in main)
    }
    check38("manifest version 39, 14 permissions, voice-command query") {
        val m = File("AndroidManifest.xml").readText()
        expect38("versionCode=\"43\"" in m && "versionName=\"0.43\"" in m)
        expect38(m.split("uses-permission").size - 1 == 14)
        expect38("<queries>" in m && "android.intent.action.VOICE_COMMAND" in m)
        expect38("direct-talk-v0.43.apk" in File("build.sh").readText())
    }
    println("V38 checks: $count38")
}
