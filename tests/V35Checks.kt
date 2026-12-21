// SPDX-License-Identifier: Apache-2.0
// v0.35: PTT reply-wait thinking tone.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count35 = 0
private fun check35(name: String, block: () -> Unit) { block(); count35++; println("PASS v35 $name") }
private fun expect35(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check35("plays only while waiting with both switches on") {
        expect35(PttThinkingTonePolicy.shouldPlay(true, true, true))
        expect35(!PttThinkingTonePolicy.shouldPlay(false, true, true))
    }
    check35("cue master off silences thinking tone") {
        expect35(!PttThinkingTonePolicy.shouldPlay(true, false, true))
    }
    check35("thinking switch off silences") {
        expect35(!PttThinkingTonePolicy.shouldPlay(true, true, false))
    }
    check35("loop endpoints are silence") {
        val pcm = PttThinkingTonePcm.generate()
        expect35(pcm.size == PttThinkingTonePcm.LOOP_MS * 16)
        expect35(pcm.first().toInt() == 0 && pcm.last().toInt() == 0)
        expect35(pcm.takeLast(1600).all { it.toInt() == 0 })
    }
    check35("amplitude stays below cues") {
        val peak = PttThinkingTonePcm.generate().maxOf { kotlin.math.abs(it.toInt()) }
        expect35(peak in 1..PttThinkingTonePcm.AMPLITUDE)
        expect35(PttThinkingTonePcm.AMPLITUDE < PttCuePcm.COMPLETE_AMPLITUDE)
    }
    check35("service gates on waiting reply phase") {
        val src = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        expect35("PttPhase.WAITING_REPLY" in src && "PttThinkingTone.start" in src && "PttThinkingTone.stop()" in src)
    }
    check35("preference defaults on and settings switch exists") {
        val prefs = File("src/gg/neighbor/musedive/UiPreferences.kt").readText()
        val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect35("thinkingToneEnabled\", true" in prefs)
        expect35("PTT返信待ちの思考音" in main)
    }
    check35("manifest version 39") {
        val m = File("AndroidManifest.xml").readText()
        expect35("versionCode=\"42\"" in m && "versionName=\"0.42\"" in m)
        expect35(m.split("uses-permission").size - 1 == 14)
    }
    check35("mode switch wait reason no longer stalls screen off") {
        val pending = PendingModeSwitch(UiMode.CALL, 0, 1)
        val base = ModeSwitchState(UiMode.PTT, false, VoicePhase.IDLE, true, false, true, true, false, resumed = false)
        expect35(modeSwitchWaitReason(pending, base) == "other")
        expect35(modeSwitchScreenLabel(false) == "screen-off")
        expect35(modeSwitchWaitReason(pending, base.copy(pttActive = true)) == "ptt-active")
        expect35(modeSwitchWaitReason(pending, base.copy(voicePhase = VoicePhase.ENDING)) == "voice-cleanup")
    }
    check35("pending launch schedules periodic retry") {
        val src = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect35(src.split("if (auto.pending) scheduleDeferredCloseCheck()").size - 1 >= 2)
    }
    check35("mode switch wait is logged once with reason") {
        val src = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect35("ModeSwitch: wait reason=" in src && "modeSwitchWaitLoggedFor" in src)
    }
    check35("normal link auto-connect is maintained in render") {
        val src = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect35("lastAutoLinkAttemptMs" in src && "!app.status.linkConnected.value" in src)
    }
    check35("auto link blocked during call grace") {
        expect35(normalLinkAutoBlocked(UiMode.CALL, grace = true, pending = false, voice = false))
        expect35(!normalLinkAutoBlocked(UiMode.CALL, grace = false, pending = false, voice = false))
        expect35(normalLinkAutoBlocked(UiMode.PTT, grace = false, pending = false, voice = true))
    }
    println("V35 checks: $count35")
}
