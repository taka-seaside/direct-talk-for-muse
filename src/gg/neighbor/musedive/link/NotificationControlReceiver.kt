// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Explicit, non-exported on every supported API. Stale actions never start a service. */
class NotificationControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MuseLinkService.notificationControl(intent.action)
    }
}
