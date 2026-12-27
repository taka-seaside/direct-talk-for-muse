// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.pairing

/** Used under the peripheral lock. Empty queue alone is insufficient: the last
 * notification must receive its successful callback before the linger begins. */
internal class PairingNotificationDrain {
    enum class Decision { WAIT, COMPLETE, TIMEOUT }
    private val packets = ArrayDeque<ByteArray>()
    private var inFlight = false
    private var savedAt: Long? = null
    private var drainedAt: Long? = null
    fun enqueue(values: List<ByteArray>) { packets.addAll(values) }
    fun next(): ByteArray? {
        if (inFlight) return null
        return packets.removeFirstOrNull()?.also { inFlight = true }
    }
    fun sent() { inFlight = false }
    fun saved(now: Long) { savedAt = now; drainedAt = null }
    fun decision(now: Long): Decision {
        val began = savedAt ?: return Decision.WAIT
        if (!inFlight && packets.isEmpty() && drainedAt == null) drainedAt = now
        val drained = drainedAt
        return when {
            drained != null -> if (now - drained >= LINGER_MS) Decision.COMPLETE else Decision.WAIT
            now - began >= DRAIN_TIMEOUT_MS -> Decision.TIMEOUT
            else -> Decision.WAIT
        }
    }
    fun clear() { packets.clear(); inFlight = false; savedAt = null; drainedAt = null }
    companion object {
        const val LINGER_MS = 3_000L
        const val DRAIN_TIMEOUT_MS = 15_000L
    }
}
