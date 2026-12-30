package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Source-faithful port of Ascent PageTranslation's RetryAllowance.
 *
 * This is distinct from PageRetries (the reader-page loader retry policy): it tracks unsettled
 * translation page IDs, a shared delayed retry signal, and the source's finite retry allowance.
 */
internal class AscentRetryAllowance(
    private val max: Int = 12,
    private val firstDelayMs: Long = 5_000L,
    private val maxDelayMs: Long = 30_000L,
    private val waitMs: Long = 20_000L,
) {
    private data class Failing(
        val since: Long,
        var times: Int = 0,
        var wantAt: Long = 0L,
    )

    private var left = max
    private var pending = false
    private var dueAt = 0L
    private val failing = HashMap<String, Failing>()
    private val unsettled = HashSet<String>()

    init {
        require(max >= 0)
        require(firstDelayMs > 0L)
        require(maxDelayMs >= firstDelayMs)
        require(waitMs >= 0L)
    }

    @Synchronized
    fun failed(pageId: String, now: Long): Long? {
        val state = failing.getOrPut(pageId) { Failing(since = now) }
        state.times++
        state.wantAt = now + (firstDelayMs * state.times).coerceAtMost(maxDelayMs)
        unsettled.add(pageId)
        return schedule(now)
    }

    @Synchronized
    fun answered(now: Long): Long? {
        left = max
        return schedule(now)
    }

    @Synchronized
    fun due(now: Long): Set<String> {
        pending = false
        val ready = unsettled.filterTo(HashSet()) { pageId ->
            wantAt(pageId, now) <= now + firstDelayMs
        }
        unsettled.removeAll(ready)
        return ready
    }

    @Synchronized
    fun next(now: Long): Long? = schedule(now)

    @Synchronized
    fun afresh(pageId: String) {
        failing.remove(pageId)
        unsettled.remove(pageId)
    }

    @Synchronized
    fun settled(pageId: String): Boolean {
        failing.remove(pageId)
        return unsettled.remove(pageId)
    }

    @Synchronized
    fun isUnsettled(pageId: String): Boolean = pageId in unsettled

    @Synchronized
    fun worthWaiting(pageId: String): Boolean {
        if (!pending || pageId !in unsettled) return false
        val state = failing[pageId] ?: return false
        val scheduledWindow = dueAt + firstDelayMs
        val retryAt = if (state.wantAt <= scheduledWindow) {
            dueAt
        } else {
            if (left <= 0) return false
            state.wantAt
        }
        return retryAt - state.since <= waitMs
    }

    @Synchronized
    fun restart() {
        left = max
    }

    @Synchronized
    fun clear() {
        restart()
        pending = false
        unsettled.clear()
        failing.clear()
    }

    @Synchronized
    internal fun remainingAllowanceForTest(): Int = left

    private fun wantAt(pageId: String, now: Long): Long =
        failing[pageId]?.wantAt ?: now

    private fun schedule(now: Long): Long? {
        val earliestWantAt = unsettled.minOfOrNull { pageId -> wantAt(pageId, now) } ?: return null
        val candidate = maxOf(earliestWantAt, now + firstDelayMs)

        if (pending) {
            if (candidate >= dueAt) return null
            dueAt = candidate
            return candidate - now
        }

        if (left <= 0) return null
        left--
        pending = true
        dueAt = candidate
        return candidate - now
    }
}
