// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.content.Context

/** Only non-secret UI preferences. Session options are captured once at call start. */
class UiPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    var lastMode: gg.neighbor.musedive.core.ui.UiMode
        get() = gg.neighbor.musedive.core.ui.restoredMode(prefs.getString("lastMode", null))
        set(value) { prefs.edit().putString("lastMode", value.name).apply() }
    var autoCallAndClose: Boolean
        get() = prefs.getBoolean("autoCallAndClose", false)
        set(value) { prefs.edit().putBoolean("autoCallAndClose", value).apply() }
    var voiceUseBluetooth: Boolean
        get() = prefs.getBoolean("voiceUseBluetooth", true)
        set(value) { prefs.edit().putBoolean("voiceUseBluetooth", value).apply() }
    var idleSeconds: Int
        get() = prefs.getInt("idleSeconds", 180).takeIf { it in listOf(90, 180, 300) } ?: 180
        set(value) { require(value in listOf(90, 180, 300)); prefs.edit().putInt("idleSeconds", value).apply() }
    var cueEnabled: Boolean
        get() = prefs.getBoolean("cueEnabled", true)
        set(value) { prefs.edit().putBoolean("cueEnabled", value).apply() }
    /** v0.35: PTT reply-wait thinking tone. Default ON; cueEnabled is the master. */
    var thinkingToneEnabled: Boolean
        get() = prefs.getBoolean("thinkingToneEnabled", true)
        set(value) { prefs.edit().putBoolean("thinkingToneEnabled", value).apply() }
}
