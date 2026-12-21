// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

/**
 * Screenshot protection (FLAG_SECURE) applies only where a token can be seen:
 * the onboarding registration step with the token input. Every other screen
 * stays screenshot-able so the user can send a screenshot to Muse and be
 * navigated through setup. Pure decision, JVM-tested for every screen/step.
 */
object SecureScreen {
    const val TOKEN_STEP = 4
    fun required(onboarding: Boolean, step: Int): Boolean = onboarding && step == TOKEN_STEP
}
