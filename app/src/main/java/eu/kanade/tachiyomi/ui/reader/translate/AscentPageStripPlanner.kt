package eu.kanade.tachiyomi.ui.reader.translate

/**
 * Kotlin port of Ascent PageTranslation.strip().
 *
 * A strip is aligned to four core pages, with one page of context on either
 * side. The initial page-byte window is narrowed to the contiguous readable
 * run containing the requested page. If its right edge remains contiguous,
 * up to eight additional following pages are supplied to translateStrip().
 *
 * This class plans the same page/key windows. The host's existing translator
 * remains the transport because Ascent's wss.i/translateStrip implementation
 * is not present in the extracted source tree.
 */
internal object AscentPageStripPlanner {

    const val CORE_PAGES = 4
    const val CONTEXT_PAGES = 1
    const val FOLLOWING_PAGES = 8

    data class Plan(
        val requestedPage: Int,
        val alignedCoreStart: Int,
        val alignedCoreEndExclusive: Int,
        val contextStart: Int,
        val contextEndExclusive: Int,
        val currentLocalIndex: Int,
        val coreStartLocalIndex: Int,
        val coreEndLocalIndex: Int,
        val hasMoreAbove: Boolean,
        val hasMoreBelow: Boolean,
        val followingPageIndexes: List<Int>,
    ) {
        val contextPageIndexes: IntRange
            get() = contextStart until contextEndExclusive
    }

    /**
     * [isReadable] represents Ascent's PageTranslation.read(page) != null.
     * The requested page itself is assumed readable because its encoded bytes
     * are already passed to strip().
     */
    fun plan(
        requestedPage: Int,
        pageCount: Int,
        manyScreensTall: Boolean,
        isReadable: (Int) -> Boolean,
    ): Plan? {
        if (pageCount < 2 || requestedPage !in 0 until pageCount) return null

        val coreStart = (requestedPage / CORE_PAGES) * CORE_PAGES
        val coreEnd = minOf(pageCount, coreStart + CORE_PAGES)
        val initialStart = maxOf(0, coreStart - CONTEXT_PAGES)
        val initialEnd = minOf(pageCount, coreEnd + CONTEXT_PAGES)
        val requestedLocal = requestedPage - initialStart

        var contiguousStartLocal = requestedLocal
        while (
            contiguousStartLocal > 0 &&
            isReadable(initialStart + contiguousStartLocal - 1)
        ) {
            contiguousStartLocal--
        }

        var contiguousEndLocal = requestedLocal + 1
        while (
            contiguousEndLocal < initialEnd - initialStart &&
            isReadable(initialStart + contiguousEndLocal)
        ) {
            contiguousEndLocal++
        }

        val contextStart = initialStart + contiguousStartLocal
        val contextEnd = initialStart + contiguousEndLocal

        if (contextEnd - contextStart < 2 && !manyScreensTall) return null

        val following = ArrayList<Int>(FOLLOWING_PAGES)
        // In Ascent this branch runs only when the right contiguous edge equals
        // the end of the initial [previous + 4 core + next] byte array.
        if (contiguousEndLocal == initialEnd - initialStart) {
            var next = initialEnd
            val limit = minOf(pageCount, initialEnd + FOLLOWING_PAGES)
            while (next < limit && isReadable(next)) {
                following += next
                next++
            }
        }

        return Plan(
            requestedPage = requestedPage,
            alignedCoreStart = coreStart,
            alignedCoreEndExclusive = coreEnd,
            contextStart = contextStart,
            contextEndExclusive = contextEnd,
            currentLocalIndex = requestedPage - contextStart,
            coreStartLocalIndex = (coreStart - contextStart).coerceAtLeast(0),
            coreEndLocalIndex = (coreEnd - contextStart).coerceAtMost(contextEnd - contextStart),
            hasMoreAbove = contextStart > 0,
            hasMoreBelow = contextEnd < pageCount,
            followingPageIndexes = following,
        )
    }
}
