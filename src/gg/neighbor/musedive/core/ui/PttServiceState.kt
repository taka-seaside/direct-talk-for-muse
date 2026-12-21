// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** CAS updates also recheck the phase when a concurrent FINISHED publication wins. */
fun MutableStateFlow<PttProbeSnapshot>.cancelActivePtt() = update {
    if (it.active) it.copy(phase = PttPhase.CANCELLING) else it
}

/** Single owner for Service publications, including teardown before the worker starts. */
class PttSnapshotOwner(private val state: MutableStateFlow<PttProbeSnapshot>) {
    private var destroyed = false
    @Synchronized fun publish(snapshot: PttProbeSnapshot) {
        if (!destroyed) state.value = snapshot
    }
    @Synchronized fun destroy() {
        destroyed = true
        state.update { if (it.active) PttProbeSnapshot() else it }
    }
}

/** Reserve before FGS promotion / queuing, so both entry points observe the same exclusion. */
class PttStartReservation {
    enum class Owner { VOICE, PTT }
    private var owner: Owner? = null
    @Synchronized fun reserve(candidate: Owner, eligible: () -> Boolean): Boolean {
        if (owner != null || !eligible()) return false
        owner = candidate
        return true
    }
    @Synchronized fun release(candidate: Owner) {
        if (owner == candidate) owner = null
    }
}

/** Use the FINISHED snapshot's deadline in both UI and Service; tolerate an early timer wake.
 * A previous run must not clear a later run's cooldown or change an active phase. */
suspend fun MutableStateFlow<PttProbeSnapshot>.releasePttCooldown(
    deadline: Long, now: () -> Long, pause: suspend (Long) -> Unit = { delay(it) },
) {
    while (true) {
        val remaining = deadline - now()
        if (remaining <= 0) break
        pause(remaining)
    }
    update { if (it.phase == PttPhase.FINISHED && it.retryAfterMs == deadline) it.copy(retryAfterMs = 0) else it }
}

/** One cancellable TTL worker; a queued expiration is invalidated by replacement/cancellation too. */
class PttExpiryTimer(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val now: () -> Long,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private var job: kotlinx.coroutines.Job? = null
    private var version = 0L
    @Synchronized fun cancel() { version++; job?.cancel(); job = null }
    @Synchronized fun schedule(deadline: Long, post: (() -> Unit) -> Unit, expire: () -> Unit) {
        cancel()
        if (deadline == 0L) return
        val token = version
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            while (now() < deadline) pause((deadline - now()).coerceAtLeast(1))
            post { if (synchronized(this@PttExpiryTimer) { token == version }) expire() }
        }.also { it.start() }
    }
}

/** Use the worker's terminal snapshot, even after the Service has discarded its UI generation. */
fun pttResultDiagnostic(out: PttProbeSnapshot, retryCount: Int) =
    "PTT result: resultCategory=${out.result} retryCount=$retryCount replyCount=${out.diagnostics.replyMessages} ${out.diagnostics}"
