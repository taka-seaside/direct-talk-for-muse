// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

/** One lock covers requested types, OS promotion, commit and rollback. No stale Boolean
 * arguments computed by another thread can overwrite an accepted microphone request. */
data class ForegroundTypes(val voice: Boolean = false, val microphone: Boolean = false, val media: Boolean = false) {
    val audio get() = voice || microphone
    val playback get() = audio || media
}
class ForegroundState(private val promote: (ForegroundTypes) -> Boolean) {
    private var requested = ForegroundTypes()
    val types: ForegroundTypes @Synchronized get() = requested
    @Synchronized fun refresh(): Boolean = promote(requested)
    @Synchronized fun voice(active: Boolean): Boolean = update(requested.copy(voice = active))
    @Synchronized fun capture(active: Boolean): Boolean = update(requested.copy(microphone = active, media = active || requested.media))
    @Synchronized fun media(active: Boolean): Boolean = update(requested.copy(media = active))
    @Synchronized fun releasePtt(phase: PttPhase, capturing: Boolean): Boolean =
        update(requested.copy(microphone = capturing, media = pttForegroundMedia(phase)))
    private fun update(next: ForegroundTypes): Boolean {
        val before = requested
        requested = next
        if (promote(next)) return true
        requested = before
        return false
    }
}

/** Local controls never instantiate a foreground service. */
fun dispatchServiceControl(local: Boolean, alive: Boolean, control: () -> Unit, start: () -> Boolean): Boolean {
    if (!local) return start()
    if (alive) control()
    return true
}
