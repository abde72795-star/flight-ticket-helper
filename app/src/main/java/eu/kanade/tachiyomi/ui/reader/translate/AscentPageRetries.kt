package eu.kanade.tachiyomi.ui.reader.translate

/** Ascent's PageRetries: a failed page is tried again after 3, 6 and 15 seconds, then left alone. */
internal class AscentPageRetries<K>(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val failures = HashMap<K, Long>()
    private val taken = HashMap<K, Int>()

    @Synchronized
    fun failed(page: K) {
        failures[page] = clock()
    }

    @Synchronized
    fun loaded(page: K) {
        failures.remove(page)
        taken.remove(page)
    }

    /** Milliseconds until the next try, or null when there is nothing left to try. */
    @Synchronized
    fun waitBeforeRetry(page: K): Long? {
        val failedAt = failures[page] ?: return null
        val delay = DELAYS_MS.getOrNull(taken[page] ?: 0) ?: return null
        return (failedAt + delay - clock()).coerceAtLeast(0L)
    }

    /** Uses up one try, when its time has come. */
    @Synchronized
    fun take(page: K): Boolean {
        if (waitBeforeRetry(page) != 0L) return false
        taken[page] = (taken[page] ?: 0) + 1
        return true
    }

    private companion object {
        val DELAYS_MS = longArrayOf(3_000, 6_000, 15_000)
    }
}
