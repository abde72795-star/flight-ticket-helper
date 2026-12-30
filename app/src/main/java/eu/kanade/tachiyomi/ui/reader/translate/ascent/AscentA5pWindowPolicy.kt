package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Direct ports of the reusable t3l helpers called by a5p.m262o/m263r.
 */
internal object AscentA5pWindowPolicy {

    /**
     * t3l.c(baseBudget, expandedBudget, currentBytes, neighbourBytes).
     *
     * Expand the working budget only when the current allocation is positive and within the
     * base budget, and adding the neighbour exceeds base but stays within the expanded ceiling.
     */
    fun chooseWorkingBudget(
        baseBudgetBytes: Long,
        expandedBudgetBytes: Long,
        currentWorkingBytes: Long,
        neighbourWorkingBytes: Long,
    ): Long {
        require(baseBudgetBytes >= 0L && expandedBudgetBytes >= 0L)
        if (
            currentWorkingBytes <= 0L ||
            currentWorkingBytes > baseBudgetBytes ||
            neighbourWorkingBytes <= 0L
        ) {
            return baseBudgetBytes
        }

        val combined = runCatching {
            Math.addExact(currentWorkingBytes, neighbourWorkingBytes)
        }.getOrElse { return baseBudgetBytes }

        return if (
            combined > baseBudgetBytes &&
            combined <= expandedBudgetBytes
        ) {
            combined
        } else {
            baseBudgetBytes
        }
    }

    /**
     * t3l.g(current, first, endExclusive, backwardFirst).
     *
     * The currently read page is always first. The remaining pages are interleaved in
     * near-to-far order, with the backward side emitted before/after the forward side
     * according to the source boolean.
     */
    fun pageOrder(
        currentIndex: Int,
        firstIndex: Int,
        endExclusive: Int,
        backwardFirst: Boolean,
    ): List<Int> {
        val result = ArrayList<Int>(maxOf(1, endExclusive - firstIndex))
        result += currentIndex

        var previous = currentIndex - 1
        var next = currentIndex + 1
        while (previous >= firstIndex || next < endExclusive) {
            if (backwardFirst && previous >= firstIndex) {
                result += previous
                previous--
            }

            if (next < endExclusive) {
                result += next
                next++
            }

            if (!backwardFirst && previous >= firstIndex) {
                result += previous
                previous--
            }
        }
        return result
    }
}
