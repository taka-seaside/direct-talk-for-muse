// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

/** Only these two values cross the exported trampoline. No source extras, data,
 *  categories, component or flags can enter the outgoing intent. */
data class AssistLaunch(val action: String, val flags: Int)

fun assistLaunch(action: String?): AssistLaunch? = when (action) {
    "android.intent.action.ASSIST", "android.intent.action.VOICE_COMMAND" ->
        AssistLaunch(action, 0x10000000 or 0x04000000 or 0x20000000) // NEW_TASK | CLEAR_TOP | SINGLE_TOP
    else -> null
}

data class AssistLockPolicy(val showWhenLocked: Boolean, val turnScreenOn: Boolean)

/** Wake is a fresh launch request, never restored after a configuration change. */
fun assistLockPolicy(assistSession: Boolean, main: Boolean, paired: Boolean, wakeRequested: Boolean): AssistLockPolicy {
    val show = assistSession && main && paired
    return AssistLockPolicy(show, show && wakeRequested)
}
