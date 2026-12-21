// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * v0.30 prototype: the agent may ask the phone to switch between call and
 * PTT mode through the registered `directtalk.set_mode` command. The handler
 * only queues; the Activity applies the switch at a safe moment. Validation
 * is an allowlist: exactly one `mode` string, "call" or "ptt", nothing else.
 */
object ModeSwitchCommand {
    const val NAME = "directtalk.set_mode"
    const val QUEUE_LIMIT_MS = 180_000L

    sealed class Parsed {
        data class Accepted(val target: UiMode) : Parsed()
        data class Rejected(val reason: String) : Parsed()
    }

    fun parse(command: String, params: JsonObject): Parsed {
        if (command != NAME) return Parsed.Rejected("unsupported")
        if (params.keys != setOf("mode")) return Parsed.Rejected("invalid_params")
        val raw = params["mode"] as? JsonPrimitive ?: return Parsed.Rejected("invalid_params")
        if (!raw.isString) return Parsed.Rejected("invalid_params")
        return when (raw.content) {
            "call" -> Parsed.Accepted(UiMode.CALL)
            "ptt" -> Parsed.Accepted(UiMode.PTT)
            else -> Parsed.Rejected("invalid_mode")
        }
    }
}

data class PendingModeSwitch(val target: UiMode, val queuedAtMs: Long, val id: Long)

enum class ModeSwitchAction {
    WAIT, DROP, START_CALL, END_CALL, APPLY_PTT_STANDBY, APPLY_PTT_AND_RECORD, ALREADY
}

data class ModeSwitchState(
    val currentMode: UiMode,
    val voiceActive: Boolean,
    val voicePhase: VoicePhase,
    val voiceAudioClosed: Boolean,
    val pttActive: Boolean,
    val mainScreen: Boolean,
    val paired: Boolean,
    val pairingActive: Boolean,
    val resumed: Boolean,
    /** v0.33: auto start/end toggle. Gates opening the mic after a switch. */
    val autoEnabled: Boolean = false,
    /** v0.33: this queued switch is the one that ended the call. */
    val endedCallForSwitch: Boolean = false,
)

/** Pure transition decision; the Activity executes the returned action. */
fun decideModeSwitch(pending: PendingModeSwitch, s: ModeSwitchState, nowMs: Long): ModeSwitchAction {
    if (nowMs - pending.queuedAtMs > ModeSwitchCommand.QUEUE_LIMIT_MS) return ModeSwitchAction.DROP
    if (!s.paired || s.pairingActive) return ModeSwitchAction.DROP
    if (!s.mainScreen) return ModeSwitchAction.WAIT
    return when (pending.target) {
        UiMode.CALL -> when {
            s.voiceActive || s.voicePhase in setOf(
                VoicePhase.CONNECTING, VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING) ->
                ModeSwitchAction.ALREADY
            s.pttActive -> ModeSwitchAction.WAIT
            s.voicePhase != VoicePhase.IDLE || !s.voiceAudioClosed -> ModeSwitchAction.WAIT
            // v0.36: an explicit set_mode command proceeds with the screen
            // off. The user asked for the switch by voice; the resident
            // FGS already owns the mic type across the transition, so no
            // visible activity is required. Ordinary auto-start keeps
            // its resumed gate elsewhere.
            else -> ModeSwitchAction.START_CALL
        }
        UiMode.PTT -> when {
            s.voiceActive -> ModeSwitchAction.END_CALL
            s.voicePhase != VoicePhase.IDLE || !s.voiceAudioClosed -> ModeSwitchAction.WAIT
            // v0.33 return path: a switch that ended the call flows into
            // PTT recording after the usual grace, mirroring PTT -> call,
            // but only with the auto toggle ON. The toggle is the user's
            // standing consent to open the mic automatically; with it OFF
            // the switch lands on PTT standby and waits for a tap. A ptt
            // command that did not end a call (already standby) also lands
            // on standby: it must not start recording out of nowhere.
            s.endedCallForSwitch && s.autoEnabled -> ModeSwitchAction.APPLY_PTT_AND_RECORD
            else -> ModeSwitchAction.APPLY_PTT_STANDBY
        }
    }
}

/** Fixed-label reason a queued switch is waiting, for diagnostics.
 * v0.36: screen-off no longer waits; resumed only labels the log line. */
fun modeSwitchWaitReason(pending: PendingModeSwitch, s: ModeSwitchState): String = when {
    !s.mainScreen -> "not-main"
    pending.target == UiMode.CALL && s.pttActive -> "ptt-active"
    pending.target == UiMode.CALL && (s.voicePhase != VoicePhase.IDLE || !s.voiceAudioClosed) -> "voice-cleanup"
    pending.target == UiMode.PTT && (s.voicePhase != VoicePhase.IDLE || !s.voiceAudioClosed) -> "voice-cleanup"
    else -> "other"
}

fun modeSwitchScreenLabel(resumed: Boolean) = if (resumed) "screen-on" else "screen-off"
