package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * A permit that goes to the waiter with the lowest priority value. The value is read when the
 * permit is handed over, so pages are re-ordered as the reader moves.
 *
 * // KMK: [permits] > 1 adds permits that only a waiter whose priority is at most [urgentUpTo] may take,
 * so the page in front of the reader never queues behind background work. The defaults behave as before.
 */
internal class PriorityGate(
    // KMK -->
    private val permits: Int = 1,
    private val urgentUpTo: Int = Int.MIN_VALUE,
    // KMK <--
) {
    private class Waiter(val priority: () -> Int) {
        val granted = CompletableDeferred<Unit>()
    }

    private val waiters = mutableListOf<Waiter>()
    // KMK -->
    private var inUse = 0

    /** Permits any waiter may take; the rest are kept for urgent ones. */
    private val general get() = if (permits > 1 && urgentUpTo != Int.MIN_VALUE) permits - 1 else permits

    private fun mayTake(priorityValue: Int, used: Int) = used < general || (used < permits && priorityValue <= urgentUpTo)
    // KMK <--

    suspend fun acquire(priority: () -> Int) {
        val waiter = synchronized(waiters) {
            // KMK -->
            if (mayTake(priority(), inUse)) {
                inUse++
                return
            }
            // KMK <--
            Waiter(priority).also { waiters.add(it) }
        }
        try {
            waiter.granted.await()
        } catch (e: CancellationException) {
            // Already removed means the permit was handed to this waiter: pass it on.
            if (!synchronized(waiters) { waiters.remove(waiter) }) release()
            throw e
        }
    }

    /** Held permit only: lets a waiter that is nearer to the reader go first, then takes it back. */
    suspend fun yieldTo(priority: () -> Int) {
        val waiter = synchronized(waiters) {
            val next = waiters.minByOrNull { it.priority() }
            if (next == null || next.priority() >= priority()) return
            waiters.remove(next)
            next.granted.complete(Unit)
            Waiter(priority).also { waiters.add(it) }
        }
        waiter.granted.await()
    }

    // KMK -->
    /**
     * Held permit only: lets a waiter that is strictly nearer to the reader go first, then takes the permit back.
     * Equal or farther waiters change nothing, so a page keeps reading until something more urgent arrives.
     * [onLostPermit] runs when the caller is cancelled while waiting to get the permit back (it no longer holds it).
     */
    suspend fun yieldToNearer(priority: () -> Int, onLostPermit: () -> Unit) {
        val waiter = synchronized(waiters) {
            val next = waiters.minByOrNull { it.priority() }
            if (next == null || next.priority() >= priority()) return
            waiters.remove(next)
            next.granted.complete(Unit)
            Waiter(priority).also { waiters.add(it) }
        }
        try {
            waiter.granted.await()
        } catch (e: CancellationException) {
            // Still queued means the permit was never handed back; otherwise this caller holds it again.
            if (synchronized(waiters) { waiters.remove(waiter) }) onLostPermit()
            throw e
        }
    }
    // KMK <--

    fun release() {
        synchronized(waiters) {
            // KMK -->
            // The freed permit goes to the nearest waiter that may take it; with a reserved permit, a farther
            // waiter cannot, so it stays queued and the permit stays free for an urgent page.
            val used = inUse - 1
            val next = waiters.filter { mayTake(it.priority(), used) }.minByOrNull { it.priority() }
            if (next == null) {
                inUse = used
            } else {
                waiters.remove(next)
                next.granted.complete(Unit)
            }
            // KMK <--
        }
    }
}
// KMK <--
