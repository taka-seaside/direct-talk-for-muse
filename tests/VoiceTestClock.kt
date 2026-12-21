// SPDX-License-Identifier: Apache-2.0
package directtest

import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.*

/** Minimal deterministic coroutine clock; no new dependency. Used only by JVM deadline tests. */
@OptIn(InternalCoroutinesApi::class)
internal class VoiceTestClock : CoroutineDispatcher(), Delay {
    @Volatile var now = 0L; private set
    private var sequence = 0L
    private class Task(val at: Long, val sequence: Long, val run: Runnable) : Comparable<Task> {
        @Volatile var cancelled = false
        override fun compareTo(other: Task) = compareValuesBy(this, other, { it.at }, { it.sequence })
    }
    private val pending = PriorityQueue<Task>()
    @Synchronized private fun schedule(delay: Long, run: Runnable): Task = Task(now + delay, sequence++, run).also { pending.add(it) }
    override fun dispatch(context: CoroutineContext, block: Runnable) { schedule(0, block) }
    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val task = schedule(timeMillis, Runnable { if (continuation.isActive) continuation.resume(Unit) })
        continuation.invokeOnCancellation { task.cancelled = true }
    }
    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val task = schedule(timeMillis, block)
        return DisposableHandle { task.cancelled = true }
    }
    @Synchronized fun advanceBy(ms: Long) {
        val until = now + ms
        var steps = 0
        while (pending.isNotEmpty() && pending.peek().at <= until) {
            check(steps++ < 100000) { "virtual clock did not settle" }
            val task = pending.remove()
            now = task.at
            if (!task.cancelled) task.run.run()
        }
        now = until
    }
}
