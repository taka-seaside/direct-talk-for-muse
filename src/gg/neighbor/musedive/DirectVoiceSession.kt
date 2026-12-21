// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import gg.neighbor.musedive.core.ui.assistLaunch

class DirectVoiceSession(sessionContext: Context) : VoiceInteractionSession(sessionContext) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        try {
            val launch = assistLaunch(Intent.ACTION_ASSIST) ?: return
            runCatching { startAssistantActivity(launch.toMainIntent(context)) }
                .onFailure { runCatching { context.startActivity(launch.toMainIntent(context)) } }
        } finally {
            // No PTT toggle: MainActivity owns all automatic start decisions.
            try { hide() } finally { finish() }
        }
    }
}
