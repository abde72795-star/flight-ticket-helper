package eu.kanade.tachiyomi.ui.reader.ascent

/**
 * Kotlin port of Ascent RetryAllowance.smali and its Failing record.
 *
 * The retry budget is consumed when a new timer is scheduled, not once for
 * every failed page. While a timer is already pending, an earlier deadline
 * may replace it without consuming another allowance.
 */
internal class AscentRetryAllowance(
    private val max: Int,
    private val firstDelayMs: Long,
    private val maxDelayMs: Long,
    private val waitMs: Long,
) {
    private data class Failing(
        val since: Long,
        var times: Int = 0,
        var wantAt: Long = 0L,
    )

    private val failing = HashMap<String, Failing>()
    private val unsettled = HashSet<String>()

    private var left: Int = max
    private var pending: Boolean = false
    private var dueAt: Long = 0L

    init {
        require(max >= 0)
        require(firstDelayMs >= 0L)
        require(maxDelayMs >= firstDelayMs)
        require(waitMs >= 0L)
    }

    private fun wantAt(
        key: String,
        now: Long,
    ): Long = failing[key]?.wantAt ?: now

    /**
     * Chooses the earliest outstanding retry deadline, but never earlier
     * than now + firstDelayMs.
     *
     * Returns a delay in milliseconds, or null when no retry can be
     * scheduled. This follows RetryAllowance.schedule().
     */
    private fun schedule(now: Long): Long? {
        val earliest = unsettled.minOfOrNull { key ->
            wantAt(key, now)
        } ?: return null

        val nextDue = maxOf(
            earliest,
            now + firstDelayMs,
        )

        if (pending) {
            if (nextDue >= dueAt) return null

            dueAt = nextDue
            return nextDue - now
        }

        if (left <= 0) return null

        left--
        pending = true
        dueAt = nextDue
        return nextDue - now
    }

    fun afresh(key: String) {
        failing.remove(key)
        unsettled.remove(key)
    }

    /**
     * A successful answer replenishes the global allowance and then
     * recalculates the next outstanding retry.
     */
    fun answered(now: Long): Long? {
        left = max
        return schedule(now)
    }

    fun clear() {
        restart()
        pending = false
        unsettled.clear()
        failing.clear()
    }

    /**
     * Returns and removes retry keys whose wantAt is within
     * now + firstDelayMs. This is the exact due() cutoff.
     */
    fun due(now: Long): Set<String> {
        pending = false

        val dueKeys = unsettled.filterTo(HashSet()) { key ->
            wantAt(key, now) <= now + firstDelayMs
        }

        unsettled.removeAll(dueKeys)
        return dueKeys
    }

    /**
     * Records a failed key. Delay grows linearly by failure count and is
     * capped at maxDelayMs, matching RetryAllowance.failed().
     */
    fun failed(
        key: String,
        now: Long,
    ): Long? {
        val state = failing.getOrPut(key) {
            Failing(since = now)
        }

        state.times++

        val delay = minOf(
            firstDelayMs * state.times.toLong(),
            maxDelayMs,
        )

        state.wantAt = now + delay
        unsettled += key

        return schedule(now)
    }

    fun isUnsettled(key: String): Boolean =
        key in unsettled

    fun next(now: Long): Long? =
        schedule(now)

    fun restart() {
        left = max
    }

    fun settled(key: String): Boolean {
        failing.remove(key)
        return unsettled.remove(key)
    }

    /**
     * Exact worthWaiting test from Ascent:
     * - timer pending;
     * - key unsettled;
     * - key has a failure record;
     * - if its deadline lies beyond dueAt + firstDelayMs, another allowance
     *   must remain;
     * - time from the first failure to wantAt must not exceed waitMs.
     */
    fun worthWaiting(key: String): Boolean {
        if (!pending || key !in unsettled) return false

        val state = failing[key] ?: return false

        val withinCurrentWindow =
            state.wantAt <= dueAt + firstDelayMs

        if (!withinCurrentWindow && left <= 0) return false

        return state.wantAt - state.since <= waitMs
    }

    internal fun remainingAllowance(): Int = left
    internal fun isPending(): Boolean = pending
    internal fun pendingDueAt(): Long = dueAt
}
