package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Direct port of f5r.a(sliceCount, readingAt, alreadyDone).
 *
 * The first range is the reader's current slice when it is not done. Forward work is emitted
 * next as runs of at most two adjacent slices, followed by backward runs of at most two slices.
 * This order is the original look-at-first, then forward, then backward priority.
 */
internal object AscentA5pSliceRangePlanner {

    fun pendingRanges(
        sliceCount: Int,
        readingAt: Float,
        alreadyDone: BooleanArray,
    ): List<IntRange> {
        if (sliceCount <= 0) return emptyList()
        require(alreadyDone.size >= sliceCount)

        val boundedReadingAt = readingAt.coerceIn(0f, 0.999f)
        val current = (boundedReadingAt * sliceCount.toFloat()).toInt()
            .coerceIn(0, sliceCount - 1)
        val result = ArrayList<IntRange>()

        if (!alreadyDone[current]) result += current..current

        var forward = current + 1
        while (forward < sliceCount) {
            if (alreadyDone[forward]) {
                forward++
                continue
            }

            val last = if (
                forward + 1 < sliceCount &&
                !alreadyDone[forward + 1]
            ) {
                forward + 1
            } else {
                forward
            }
            result += forward..last
            forward = last + 1
        }

        var backward = current - 1
        while (backward >= 0) {
            if (alreadyDone[backward]) {
                backward--
                continue
            }

            val first = if (
                backward - 1 >= 0 &&
                !alreadyDone[backward - 1]
            ) {
                backward - 1
            } else {
                backward
            }
            result += first..backward
            backward = first - 1
        }

        return result
    }
}
