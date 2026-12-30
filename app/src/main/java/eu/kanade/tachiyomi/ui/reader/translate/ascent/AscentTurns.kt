package eu.kanade.tachiyomi.ui.reader.translate.ascent

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Kotlin port of Ascent PageTranslation.Turns.
 * The waiter with the smallest distance to the reading position acquires first.
 */
internal class AscentTurns {

    private data class Waiter(val distance: () -> Int)

    private val lock = ReentrantLock()
    private val released = lock.newCondition()
    private val waiting = ArrayList<Waiter>()
    private var taken = false

    fun enter(
        far: () -> Int,
        isActive: () -> Boolean = { true },
        nearerMayAsk: () -> Boolean = { true },
    ): Boolean {
        val waiter = Waiter(far)
        lock.lock()
        try {
            waiting.add(waiter)
            // Source waits once before the main arbitration loop when the reader is
            // currently far away and a nearer request may still arrive. Activity is
            // checked only after this initial wait, exactly as PageTranslation.Turns.enter().
            if (!taken && far() > 0 && nearerMayAsk()) {
                released.await(WAIT_INTERVAL_MS, TimeUnit.MILLISECONDS)
            }

            while (true) {
                if (!taken) {
                    val nearest = waiting.minByOrNull { it.distance() }
                    if (nearest === waiter) {
                        waiting.remove(waiter)
                        taken = true
                        return true
                    }
                }

                if (!isActive()) {
                    waiting.remove(waiter)
                    released.signalAll()
                    return false
                }

                released.await(WAIT_INTERVAL_MS, TimeUnit.MILLISECONDS)
            }
        } catch (error: Throwable) {
            waiting.remove(waiter)
            released.signalAll()
            throw error
        } finally {
            lock.unlock()
        }
    }

    fun leave() {
        lock.withLock {
            taken = false
            released.signalAll()
        }
    }

    fun nearerWaits(mine: Int): Boolean = lock.withLock {
        waiting.any { it.distance() < mine }
    }

    private companion object {
        const val WAIT_INTERVAL_MS = 250L
    }
}
