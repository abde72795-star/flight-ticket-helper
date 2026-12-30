package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Direct ports of the reusable t3l helpers called by a5p.m262o/m263r.
 */
internal object AscentA5pWindowPolicy {


    /**
     * t3l.a(): return a neighbouring page's dimensions only when the original
     * image has exactly one slice and its width matches the current page.
     */
    fun singleSliceNeighbourDimensions(
        pageCount: Int,
        pageIndex: Int,
        expectedWidth: Int,
        dimensionsAt: (Int) -> AscentImageDimensions.Dimensions?,
    ): AscentImageDimensions.Dimensions? {
        if (pageIndex !in 0 until pageCount) return null
        val dimensions = dimensionsAt(pageIndex) ?: return null
        if (AscentSliceGeometry.sliceCount(dimensions.width, dimensions.height) != 1) return null
        return dimensions.takeIf { it.width == expectedWidth }
    }

    /**
     * t3l.b(): split-neighbour variant; only pages with more than one slice qualify,
     * and the source page width must still match the current page.
     */
    fun splitSliceNeighbourDimensions(
        pageCount: Int,
        pageIndex: Int,
        expectedWidth: Int,
        dimensionsAt: (Int) -> AscentImageDimensions.Dimensions?,
    ): AscentImageDimensions.Dimensions? {
        if (pageIndex !in 0 until pageCount) return null
        val dimensions = dimensionsAt(pageIndex) ?: return null
        if (AscentSliceGeometry.sliceCount(dimensions.width, dimensions.height) <= 1) return null
        return dimensions.takeIf { it.width == expectedWidth }
    }

    /**
     * t3l.f(): decide if a single-slice neighbour can extend the current strip.
     * The source accumulator and budget are vertical pixel heights, not byte sizes.
     */
    fun canAppendSingleSliceNeighbour(
        current: AscentImageDimensions.Dimensions,
        accumulatedHeight: Long,
        maximumHeight: Long,
        neighbour: AscentImageDimensions.Dimensions?,
    ): Boolean {
        if (neighbour == null || accumulatedHeight < 0L || maximumHeight < 0L) return false
        if (neighbour.width != current.width) return false
        if (AscentSliceGeometry.sliceCount(neighbour.width, neighbour.height) != 1) return false
        val combinedHeight = runCatching {
            Math.addExact(accumulatedHeight, neighbour.height.toLong())
        }.getOrNull() ?: return false
        return combinedHeight <= maximumHeight
    }

    data class StripWindow(
        val firstIndex: Int,
        val endExclusive: Int,
    ) {
        init {
            require(firstIndex >= 0 && endExclusive > firstIndex)
        }
    }

    /**
     * Direct port of t3l.e(): grow a page window around the current page while its accumulated
     * vertical height fits currentWidth × heightMultiplier. Forward candidates are checked
     * before backward candidates on every pass. Each direction stops at its first rejected page.
     * The source returns null when the selected window spans the complete input range.
     */
    fun chooseStripWindow(
        currentIndex: Int,
        firstIndex: Int,
        endExclusive: Int,
        dimensionsAt: (Int) -> AscentImageDimensions.Dimensions?,
        isDone: (Int) -> Boolean,
        heightMultiplier: Float,
    ): StripWindow? {
        if (endExclusive - firstIndex < 2) return null
        if (currentIndex !in firstIndex until endExclusive) return null
        if (!heightMultiplier.isFinite() || heightMultiplier < 0f) return null

        val current = dimensionsAt(currentIndex) ?: return null
        val maximumHeight = (current.width.toFloat() * heightMultiplier).toLong()
        var accumulatedHeight = current.height.toLong()
        var first = currentIndex
        var next = currentIndex + 1
        var canGrowForward = true
        var canGrowBackward = true

        while (canGrowForward || canGrowBackward) {
            if (canGrowForward) {
                val candidate = if (next < endExclusive && !isDone(next)) dimensionsAt(next) else null
                if (canAppendSingleSliceNeighbour(current, accumulatedHeight, maximumHeight, candidate)) {
                    accumulatedHeight = Math.addExact(accumulatedHeight, candidate!!.height.toLong())
                    next++
                } else {
                    canGrowForward = false
                }
            }

            if (canGrowBackward) {
                val previous = first - 1
                val candidate = if (previous >= firstIndex && !isDone(previous)) dimensionsAt(previous) else null
                if (canAppendSingleSliceNeighbour(current, accumulatedHeight, maximumHeight, candidate)) {
                    accumulatedHeight = Math.addExact(accumulatedHeight, candidate!!.height.toLong())
                    first--
                } else {
                    canGrowBackward = false
                }
            }
        }

        if (first == firstIndex && next == endExclusive) return null
        return StripWindow(first, next)
    }

    /**
     * t3l.c(baseBudget, expandedBudget, currentBytes, neighbourBytes).
     *
     * Expand the working budget only when the current allocation is positive and within the
     * base budget, and adding the neighbour exceeds base but stays strictly below the expanded
     * ceiling. The expanded limit itself is reserved as the fallback ceiling, not an allocation.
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
            combined < expandedBudgetBytes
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
