package eu.kanade.tachiyomi.ui.reader.translate

/**
 * Port of Ascent PageTranslation.getAHEAD_PAGES(),
 * getNEXT_CHAPTER_PAGES(), and the page window assembled in translateAhead().
 *
 * Ascent's ReaderHost supplies phoneTier and forces aheadTier to zero on a
 * metered network. The caller supplies that already-resolved tier; this port
 * clamps it to Ascent's documented 0..2 range.
 */
internal object AscentPageAheadPolicy {

    data class Window(
        val aheadTier: Int,
        val aheadPages: Int,
        val nextChapterPages: Int,
        val currentChapterIndexes: IntRange,
        val nextChapterIndexes: IntRange,
        val shouldPrepareNextChapter: Boolean,
    )

    fun aheadPages(aheadTier: Int): Int =
        aheadTier.coerceIn(0, 2) * 2 + 8

    fun nextChapterPages(aheadTier: Int): Int =
        aheadTier.coerceIn(0, 2) + 4

    fun shouldPrepareNextChapter(
        currentIndex: Int,
        pageCount: Int,
        aheadTier: Int,
    ): Boolean {
        if (pageCount <= 0 || currentIndex !in 0 until pageCount) return false
        return currentIndex + aheadPages(aheadTier) >= pageCount - 1
    }

    fun currentChapterIndexes(
        currentIndex: Int,
        pageCount: Int,
        aheadTier: Int,
    ): IntRange {
        if (pageCount <= 0 || currentIndex !in 0 until pageCount) return IntRange.EMPTY
        val first = currentIndex + 1
        val last = minOf(pageCount - 1, currentIndex + aheadPages(aheadTier))
        return if (first <= last) first..last else IntRange.EMPTY
    }

    fun nextChapterIndexes(
        nextPageCount: Int,
        aheadTier: Int,
    ): IntRange {
        if (nextPageCount <= 0) return IntRange.EMPTY
        return 0 until minOf(nextPageCount, nextChapterPages(aheadTier))
    }

    fun plan(
        currentIndex: Int,
        pageCount: Int,
        nextPageCount: Int?,
        aheadTier: Int,
    ): Window {
        val tier = aheadTier.coerceIn(0, 2)
        val nextPages = nextChapterPages(tier)
        val prepareNext = shouldPrepareNextChapter(currentIndex, pageCount, tier)
        return Window(
            aheadTier = tier,
            aheadPages = aheadPages(tier),
            nextChapterPages = nextPages,
            currentChapterIndexes = currentChapterIndexes(currentIndex, pageCount, tier),
            nextChapterIndexes = if (prepareNext && nextPageCount != null) {
                nextChapterIndexes(nextPageCount, tier)
            } else {
                IntRange.EMPTY
            },
            shouldPrepareNextChapter = prepareNext,
        )
    }
}
