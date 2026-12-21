// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

/**
 * v0.38: earbud/glasses voice-command setup guidance.
 *
 * The voice-command route (ACTION_VOICE_COMMAND implicit resolution) is
 * separate from the default-assistant role: when another app is pinned as
 * the "always" choice, changing the default assistant does not move it.
 * This pure classification drives the onboarding/settings guidance section;
 * the Activity supplies the resolved package and renders the result.
 * Package names and app labels never enter diagnostics.
 */
enum class VoiceCommandTarget { SELF, OTHER, UNSELECTED }

/** System chooser package: resolution landing here means no "always" pin. */
const val VOICE_COMMAND_RESOLVER_PACKAGE = "android"

fun classifyVoiceCommandTarget(resolvedPackage: String?, ownPackage: String): VoiceCommandTarget = when {
    resolvedPackage == null -> VoiceCommandTarget.UNSELECTED
    resolvedPackage == ownPackage -> VoiceCommandTarget.SELF
    resolvedPackage == VOICE_COMMAND_RESOLVER_PACKAGE -> VoiceCommandTarget.UNSELECTED
    else -> VoiceCommandTarget.OTHER
}

enum class AssistantRoleRoute { HELD, REQUEST_ROLE, SETTINGS_FALLBACK, UNAVAILABLE }

/**
 * How to offer default-assistant acquisition. RoleManager exists from
 * API 29; older versions go to the default-apps settings screen. A role
 * the device does not offer falls back to settings guidance as well.
 */
fun assistantRoleRoute(sdkInt: Int, roleAvailable: Boolean, roleHeld: Boolean): AssistantRoleRoute = when {
    roleHeld -> AssistantRoleRoute.HELD
    sdkInt < 29 -> AssistantRoleRoute.SETTINGS_FALLBACK
    !roleAvailable -> AssistantRoleRoute.UNAVAILABLE
    else -> AssistantRoleRoute.REQUEST_ROLE
}

/** Fixed diagnostic labels only; never a package or app name. */
fun voiceCommandTargetLabel(target: VoiceCommandTarget): String = when (target) {
    VoiceCommandTarget.SELF -> "self"
    VoiceCommandTarget.OTHER -> "other"
    VoiceCommandTarget.UNSELECTED -> "unselected"
}

enum class AssistantRoleResult { GRANTED, IMMEDIATE_CANCEL, CANCELED }

/**
 * v0.39: on the owner's device the role-request button appeared to do
 * nothing. A request that returns not-held almost immediately never
 * showed a chooser (the system finished it silently), so that case
 * falls back to the default-apps settings screen with an on-screen
 * explanation. A slower return means the user saw and dismissed the
 * chooser; only a message is shown then.
 */
fun classifyAssistantRoleResult(roleHeld: Boolean, elapsedMs: Long): AssistantRoleResult = when {
    roleHeld -> AssistantRoleResult.GRANTED
    elapsedMs < 1200 -> AssistantRoleResult.IMMEDIATE_CANCEL
    else -> AssistantRoleResult.CANCELED
}

fun assistantRoleResultLabel(result: AssistantRoleResult): String = when (result) {
    AssistantRoleResult.GRANTED -> "granted"
    AssistantRoleResult.IMMEDIATE_CANCEL -> "immediate-cancel"
    AssistantRoleResult.CANCELED -> "canceled"
}

fun assistantRoleLabel(route: AssistantRoleRoute): String = when (route) {
    AssistantRoleRoute.HELD -> "held"
    AssistantRoleRoute.REQUEST_ROLE -> "not-held"
    AssistantRoleRoute.SETTINGS_FALLBACK -> "settings-fallback"
    AssistantRoleRoute.UNAVAILABLE -> "unavailable"
}
