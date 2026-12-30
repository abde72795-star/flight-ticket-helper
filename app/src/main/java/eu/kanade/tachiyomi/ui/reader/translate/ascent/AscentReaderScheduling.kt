package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Kotlin port of the pure helper operations in Ascent's AheadFetches.
 * Reader lifecycle, StateFlow observation and cancellation remain in PageTranslation.
 */
internal object AscentAheadFetches {
    fun below(index: Int, pageCount: Int, stitch: Boolean): Int? {
        if (!stitch || index < 0) return null
        val next = index + 1
        return next.takeIf { it < pageCount }
    }

    fun pageOf(key: String): String = key.substringBefore('#')

    fun readyRun(pageCount: Int, isReady: (Int) -> Boolean): Int {
        var index = 0
        while (index < pageCount && isReady(index)) index++
        return index
    }

    fun toAsk(
        keys: List<String>,
        firstUnreadyIndex: Int,
        isComplete: (Int) -> Boolean,
        isFetching: (String) -> Boolean,
    ): List<Int> {
        if (firstUnreadyIndex !in keys.indices) return emptyList()
        return (firstUnreadyIndex until keys.size).filter { index ->
            !isComplete(index) && !isFetching(keys[index])
        }
    }

    fun toLetGo(
        requestedKeys: Collection<String>,
        pagesToKeep: Collection<String>,
    ): List<String> {
        val keep = pagesToKeep.toHashSet()
        return requestedKeys.filter { key -> pageOf(key) !in keep }
    }
}

/**
 * Kotlin port of Ascent PageRetries, including its monotonic-clock state machine.
 * The original Smali delay literals are 0x7d0, 0x1770 and 0x3a98 (2s, 6s, 15s).
 */
internal class AscentPageRetries(
    private val clockMillis: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    private val lock = Any()
    private val failures = HashMap<Int, Long>()
    private val taken = HashMap<Int, Int>()

    fun failed(pageIndex: Int) = synchronized(lock) {
        failures[pageIndex] = clockMillis()
    }

    fun failedForGood(pageIndex: Int) = synchronized(lock) {
        failures[pageIndex] = clockMillis()
        taken[pageIndex] = RETRY_DELAYS_MS.size
    }

    fun loaded(pageIndex: Int) {
        synchronized(lock) {
            failures.remove(pageIndex)
            taken.remove(pageIndex)
        }
    }

    fun reset(pageIndex: Int) = loaded(pageIndex)

    fun take(pageIndex: Int): Boolean = synchronized(lock) {
        val wait = waitBeforeRetryLocked(pageIndex) ?: return@synchronized false
        if (wait != 0L) return@synchronized false
        taken[pageIndex] = (taken[pageIndex] ?: 0) + 1
        true
    }

    fun waitBeforeRetry(pageIndex: Int): Long? = synchronized(lock) {
        waitBeforeRetryLocked(pageIndex)
    }

    private fun waitBeforeRetryLocked(pageIndex: Int): Long? {
        val failedAt = failures[pageIndex] ?: return null
        val retryNumber = taken[pageIndex] ?: 0
        if (retryNumber !in RETRY_DELAYS_MS.indices) return null
        return (failedAt + RETRY_DELAYS_MS[retryNumber] - clockMillis()).coerceAtLeast(0L)
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        val RETRY_DELAYS_MS = longArrayOf(2_000L, 6_000L, 15_000L)
    }
}
