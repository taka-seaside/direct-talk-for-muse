// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import gg.neighbor.musedive.core.ui.AssistLaunch
import gg.neighbor.musedive.core.ui.assistLaunch

/** Always build a new explicit intent; never copy the caller's extras or flags. */
internal fun AssistLaunch.toMainIntent(context: Context): Intent =
    Intent(context, MainActivity::class.java).setAction(action).setFlags(flags)

class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            assistLaunch(intent.action)?.let { launch ->
                runCatching { startActivity(launch.toMainIntent(this)) }
            }
        } finally {
            // Theme.NoDisplay must finish even when activity launch fails.
            finish()
        }
    }
}
