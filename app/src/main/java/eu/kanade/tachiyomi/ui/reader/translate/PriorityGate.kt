package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * A single permit that goes to the waiter with the lowest priority value. The value is read when the
 * permit is handed over, so pages are re-ordered as the reader moves.
 */
internal class PriorityGate {
    private class Waiter(val priority: () -> Int) {
        val granted = CompletableDeferred<Unit>()
    }

    private val waiters = mutableListOf<Waiter>()
    private var busy = false

    suspend fun acquire(priority: () -> Int) {
        val waiter = synchronized(waiters) {
            if (!busy) {
                busy = true
                return
            }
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

    fun release() {
        synchronized(waiters) {
            val next = waiters.minByOrNull { it.priority() }
            if (next == null) {
                busy = false
            } else {
                waiters.remove(next)
                next.granted.complete(Unit)
            }
        }
    }
}
// KMK <--
