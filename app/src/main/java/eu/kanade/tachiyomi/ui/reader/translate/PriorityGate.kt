package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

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

    // KMK -->
    /** Ascent's Turns: a page not on screen waits a moment before taking a free permit, so the shown page can. */
    suspend fun acquireAfterGrace(priority: () -> Int) {
        if (priority() > 0 && synchronized(waiters) { !busy }) delay(GRACE_MS)
        acquire(priority)
    }
    // KMK <--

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
            val next = waiters.minByOrNull { it.priority() }
            if (next == null) {
                busy = false
            } else {
                waiters.remove(next)
                next.granted.complete(Unit)
            }
        }
    }

    private companion object {
        const val GRACE_MS = 250L
    }
}
// KMK <--
