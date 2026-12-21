// SPDX-License-Identifier: Apache-2.0
// v0.30: directtalk.set_mode command prototype. Allowlist validation and
// queued transition decisions; nothing else is accepted from the agent.
package directtest

import gg.neighbor.musedive.core.link.RegistrationProfiles
import gg.neighbor.musedive.core.ui.*
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private var count30 = 0
private fun check30(name: String, block: () -> Unit) { block(); count30++; println("PASS v30 $name") }
private fun expect30(value: Boolean) { if (!value) error("expectation failed") }

private fun params30(vararg pairs: Pair<String, Any>) = buildJsonObject {
    for ((k, v) in pairs) put(k, when (v) {
        is String -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); is Int -> JsonPrimitive(v)
        else -> error("bad fixture")
    })
}
private fun state30(current: UiMode = UiMode.PTT, voiceActive: Boolean = false,
    phase: VoicePhase = VoicePhase.IDLE, audioClosed: Boolean = true, pttActive: Boolean = false,
    main: Boolean = true, paired: Boolean = true, pairing: Boolean = false, resumed: Boolean = true) =
    ModeSwitchState(current, voiceActive, phase, audioClosed, pttActive, main, paired, pairing, resumed)
private fun pending30(target: UiMode, at: Long = 0) = PendingModeSwitch(target, at, 1)

fun main() {
    check30("registration exposes guide plus set_mode only in guide profile") {
        expect30(RegistrationProfiles.minimal.keys == setOf("device.guide", "directtalk.set_mode"))
        val cmd = RegistrationProfiles.minimal["directtalk.set_mode"] as JsonObject
        expect30((cmd["required"] as JsonObject).keys == setOf("mode"))
        expect30((cmd["optional"] as JsonObject).isEmpty())
        expect30("directtalk.set_mode" in RegistrationProfiles.GUIDE)
    }
    check30("allowlist accepts call and ptt only") {
        expect30(ModeSwitchCommand.parse("directtalk.set_mode", params30("mode" to "call")) ==
            ModeSwitchCommand.Parsed.Accepted(UiMode.CALL))
        expect30(ModeSwitchCommand.parse("directtalk.set_mode", params30("mode" to "ptt")) ==
            ModeSwitchCommand.Parsed.Accepted(UiMode.PTT))
    }
    check30("unknown commands and values are rejected") {
        for ((cmd, p) in listOf(
            "phone.tap" to params30("mode" to "call"),
            "directtalk.set_mode" to params30("mode" to "video"),
            "directtalk.set_mode" to params30("mode" to "CALL"),
            "directtalk.set_mode" to params30("mode" to ""),
            "system.set_mode" to params30("mode" to "call"),
        )) expect30(ModeSwitchCommand.parse(cmd, p) is ModeSwitchCommand.Parsed.Rejected)
    }
    check30("extra keys and wrong types are rejected") {
        for (p in listOf(
            params30("mode" to "call", "force" to true),
            params30("mode" to 1),
            params30("mode" to true),
            params30(),
            params30("target" to "call"),
        )) expect30(ModeSwitchCommand.parse("directtalk.set_mode", p) is ModeSwitchCommand.Parsed.Rejected)
    }
    check30("ptt turn waits then starts call after completion") {
        expect30(decideModeSwitch(pending30(UiMode.CALL), state30(pttActive = true), 1000) == ModeSwitchAction.WAIT)
        expect30(decideModeSwitch(pending30(UiMode.CALL), state30(), 2000) == ModeSwitchAction.START_CALL)
    }
    check30("call already active is a no-op") {
        expect30(decideModeSwitch(pending30(UiMode.CALL),
            state30(UiMode.CALL, voiceActive = true, phase = VoicePhase.LISTENING, audioClosed = false), 0) ==
            ModeSwitchAction.ALREADY)
    }
    check30("explicit switch proceeds screen off since v0.36") {
        expect30(decideModeSwitch(pending30(UiMode.CALL), state30(resumed = false), 0) == ModeSwitchAction.START_CALL)
    }
    check30("ptt during call ends call then waits for cleanup") {
        expect30(decideModeSwitch(pending30(UiMode.PTT),
            state30(UiMode.CALL, voiceActive = true, phase = VoicePhase.SPEAKING, audioClosed = false), 0) ==
            ModeSwitchAction.END_CALL)
        expect30(decideModeSwitch(pending30(UiMode.PTT),
            state30(UiMode.CALL, phase = VoicePhase.ENDING, audioClosed = false), 1000) == ModeSwitchAction.WAIT)
        expect30(decideModeSwitch(pending30(UiMode.PTT), state30(UiMode.CALL), 2000) ==
            ModeSwitchAction.APPLY_PTT_STANDBY)
    }
    check30("settings screen waits and queue expires") {
        expect30(decideModeSwitch(pending30(UiMode.CALL), state30(main = false), 0) == ModeSwitchAction.WAIT)
        expect30(decideModeSwitch(pending30(UiMode.CALL), state30(), 181_000) == ModeSwitchAction.DROP)
        expect30(decideModeSwitch(pending30(UiMode.PTT), state30(paired = false), 0) == ModeSwitchAction.DROP)
    }
    check30("wiring queues in service and applies in activity") {
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect30("handleInvoke(command, params)" in service && "queueModeSwitch" in service)
        expect30("applyPendingModeSwitch()" in activity && "decideModeSwitch" in activity)
        expect30("pendingModeSwitch.value != null" in activity)
    }
    println("V30 checks: $count30")
}
