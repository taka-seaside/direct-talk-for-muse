// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

/** Stop and release serialize, while blocking reads stay outside this monitor. */
class PttCaptureResource<T>(private val stop: (T) -> Unit, private val release: (T) -> Unit) {
    private var current: T? = null
    @Synchronized fun install(value: T) { check(current == null); current = value }
    @Synchronized fun use(block: (T) -> Unit) { current?.let(block) }
    @Synchronized fun unblock() { current?.let { runCatching { stop(it) } } }
    @Synchronized fun close() {
        val value = current ?: return
        current = null
        try { runCatching { stop(value) } } finally { runCatching { release(value) } }
    }
}

/** A body capture or a failed focus request must never clear another owner's route. */
class PttRouteLease {
    private var touched = false
    fun acquire(change: () -> Unit) { touched = true; change() }
    fun release(clear: () -> Unit) { if (touched) { touched = false; clear() } }
}

/** Completion from an older worker cannot detach its replacement. */
class PttWorkerSlot<T> {
    @Volatile var current: T? = null; private set
    @Synchronized fun attach(value: T) { current = value }
    @Synchronized fun finish(value: T): Boolean {
        if (current !== value) return false
        current = null
        return true
    }
}

object PttCaptureTiming {
    /** v0.31: total budget for the Bluetooth route to appear, be selected and
     * show up as the routed input. Paid only while the route is not ready;
     * a fast route proceeds immediately. The field failure was giving up
     * before the glasses finished negotiating (reply still arrived via BT). */
    const val BT_TOTAL_MS = 6_000L
    const val BT_RETRY_MS = 250L
    const val ROUTE_GRACE_MS = 1_000L
    const val TONE_DRAIN_MS = 350L
    const val STABILIZE_MS = 150L
    /** Settle between route confirmation and the start cue on Bluetooth, so
     * the output path is flowing before the audible burst. */
    const val CUE_SETTLE_MS = 150L
    fun routeDeadline(began: Long, ready: Long) = maxOf(began + BT_TOTAL_MS, ready + ROUTE_GRACE_MS)
    fun toneLifetime(ms: Long) = ms + TONE_DRAIN_MS
}

fun RecordingDiagnostics.withDevice(type: PttDeviceType) = copy(
    routedDeviceType = type,
    actualRoute = when (type) {
        PttDeviceType.SCO, PttDeviceType.BLE -> PttRoute.BLUETOOTH
        PttDeviceType.BUILTIN -> PttRoute.BODY
        else -> PttRoute.UNKNOWN
    })
