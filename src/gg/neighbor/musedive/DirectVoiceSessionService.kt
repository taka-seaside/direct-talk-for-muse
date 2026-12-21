// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive

import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class DirectVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = DirectVoiceSession(this)
}
