// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.tts

/** Queue only a generation number on the Service actor; text stays in this erasable slot. */
class SpeechHandoff {
    private var id = -1L
    private val chunks = mutableListOf<String>()
    @Synchronized fun offer(session: Long, input: List<String>, eligible: () -> Boolean): Boolean {
        if (!eligible()) return false
        clear(); id = session; chunks.addAll(input); return true
    }
    @Synchronized fun take(session: Long): MutableList<String>? {
        if (id != session) return null
        val result = chunks.toMutableList(); clear(); return result
    }
    @Synchronized fun owns(session: Long) = id == session
    @Synchronized fun clear() { chunks.clear(); id = -1 }
    val retainedChunks: Int @Synchronized get() = chunks.size
}
