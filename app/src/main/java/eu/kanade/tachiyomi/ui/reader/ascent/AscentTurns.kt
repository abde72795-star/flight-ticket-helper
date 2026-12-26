package eu.kanade.tachiyomi.ui.reader.ascent

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Kotlin port of PageTranslation.Turns.
 *
 * One translation turn is taken at a time. Waiting turns are ordered by the
 * integer returned by each priority callback; the smallest value wins.
 * A waiting turn rechecks both priority and the caller's continue predicate
 * every 250 ms.
 */
internal class AscentTurns {

    private val lock = ReentrantLock()
    private val freed = lock.newCondition()
    private val waiting = ArrayList<() -> Int>()

    private var taken = false

    fun enter(
        priority: () -> Int,
        continueWaiting: () -> Boolean = { true },
        waitBeforeTaking: () -> Boolean = { true },
    ): Boolean {
        lock.lock()

        try {
            waiting += priority

            if (!taken) {
                if (priority() > 0 && waitBeforeTaking()) {
                    freed.await(250L, TimeUnit.MILLISECONDS)
                }
            }

            while (true) {
                if (!taken) {
                    val first = waiting.minByOrNull { it() }

                    if (first === priority) {
                        waiting.remove(priority)
                        taken = true
                        return true
                    }
                }

                if (!continueWaiting()) {
                    waiting.remove(priority)
                    freed.signalAll()
                    return false
                }

                freed.await(250L, TimeUnit.MILLISECONDS)
            }
        } catch (error: Throwable) {
            waiting.remove(priority)
            freed.signalAll()
            throw error
        } finally {
            lock.unlock()
        }
    }

    fun leave() {
        lock.lock()
        try {
            taken = false
            freed.signalAll()
        } finally {
            lock.unlock()
        }
    }

    /**
     * True when any waiting turn has a numerically smaller (nearer) priority.
     */
    fun nearerWaits(priority: Int): Boolean {
        lock.lock()
        try {
            return waiting.any { it() < priority }
        } finally {
            lock.unlock()
        }
    }
}
