// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

object OnboardingValidator {
    fun deviceNameGuidance(permissions: Boolean, bluetoothOn: Boolean, valid: Boolean) = when {
        !permissions -> "Bluetooth権限が必要です"
        !bluetoothOn -> "BluetoothがOFFです。ONにして確認してください"
        valid -> "端末名の命名規則に適合しています"
        else -> "端末名の命名規則を確認してください"
    }
    fun deviceName(name: String): Boolean = Regex("MuseGadget-[A-Z0-9]+-[A-Z0-9]{6}").matches(name) && name.length <= 29
    data class Token(val prefix: Boolean, val length: Boolean, val noWhitespace: Boolean) {
        val valid get() = prefix && length && noWhitespace
    }
    fun token(value: String) = Token(value.startsWith("mgst_"), value.length >= 12, value.none { it.isWhitespace() || it.isISOControl() })
    fun permissionsRemaining(microphone: Boolean, bluetooth: Boolean, notifications: Boolean, battery: Boolean) = listOf(microphone, bluetooth, notifications, battery).count { !it }
    fun notificationsGranted(api: Int, granted: Boolean) = api < 33 || granted
}
