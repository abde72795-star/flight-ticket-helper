package eu.kanade.tachiyomi.ui.reader.ascent

/**
 * Page scheduling and strip constants copied from Ascent PageTranslation.
 *
 * This file contains the source-backed policy only. The full asynchronous
 * PageTranslation state machine is ported separately because its host
 * dependencies (ReaderHost, AheadFetches, retry/status services and the
 * concrete PageTranslator implementation) are not all present in the
 * available Ascent extraction.
 */
internal object AscentPageTranslationPolicy {

    const val AHEAD_AT = -2.0f
    const val AHEAD_FAR = 1_000_000
    const val AHEAD_WAITS = 8
    const val AHEAD_WAIT_MS = 2_500L

    const val CACHE_BYTES = 16 * 1024 * 1024
    const val PARTIALS_BYTES = 12 * 1024 * 1024

    const val CONTEXT = 1
    const val CORE = 4
    const val FOLLOWING_PAGES = 8

    const val GRACE_MS = 250L
    const val MAX_REFRESHES = 12
    const val RETRY_DELAY_MS = 5_000L
    const val RETRY_MAX_DELAY_MS = 30_000L
    const val RETRY_WAIT_MS = 20_000L
    const val STATUS_KEPT = 64

    data class CacheBudget(
        val translatedBytes: Int,
        val partialBytes: Int,
    )

    data class StripWindow(
        val coreStart: Int,
        val coreEndExclusive: Int,
        val contextStart: Int,
        val contextEndExclusive: Int,
        val followingStart: Int,
        val followingEndExclusive: Int,
    )

    /**
     * Arguments passed to PageTranslator.translateStrip after Ascent
     * trims the available images to the contiguous readable interval.
     *
     * firstContiguousIndex and afterContiguousIndex are offsets in the
     * candidate image list, matching PageTranslation's intRef/intRef2.
     */
    data class StripArguments(
        val want: Int,
        val coreFrom: Int,
        val coreTo: Int,
        val moreAbove: Boolean,
        val moreBelow: Boolean,
    )

    fun aheadPages(aheadTier: Int): Int = aheadTier * 2 + 8

    fun nextChapterPages(aheadTier: Int): Int = aheadTier + 4

    fun cacheBudget(phoneTier: Int): CacheBudget {
        val scale = 1 shl phoneTier.coerceIn(0, 2)
        return CacheBudget(
            translatedBytes = CACHE_BYTES * scale,
            partialBytes = PARTIALS_BYTES * scale,
        )
    }

    /**
     * The exact strip boundaries from PageTranslation.strip():
     *
     * coreStart = (pageIndex / 4) * 4
     * coreEnd   = min(pageCount, coreStart + 4)
     * context   = one page before and one page after the core.
     * following = up to eight more pages, only when the immediate
     * trailing context image is available.
     */
    fun stripWindow(
        pageIndex: Int,
        pageCount: Int,
    ): StripWindow? {
        if (pageCount <= 0 || pageIndex !in 0 until pageCount) return null

        val coreStart = (pageIndex / CORE) * CORE
        val coreEnd = minOf(pageCount, coreStart + CORE)
        val contextStart = maxOf(0, coreStart - CONTEXT)
        val contextEnd = minOf(pageCount, coreEnd + CONTEXT)
        val followingStart = contextEnd
        val followingEnd = minOf(pageCount, contextEnd + FOLLOWING_PAGES)

        return StripWindow(
            coreStart = coreStart,
            coreEndExclusive = coreEnd,
            contextStart = contextStart,
            contextEndExclusive = contextEnd,
            followingStart = followingStart,
            followingEndExclusive = followingEnd,
        )
    }

    /**
     * Exact index arithmetic used immediately before translateStrip().
     *
     * pageTranslator.translateStrip(
     *   keys, images, want, coreFrom, coreTo,
     *   sourceLang, targetLang, moreAbove, moreBelow, progress,
     *   followingKeys, followingImages
     * )
     */
    fun stripArguments(
        pageIndex: Int,
        pageCount: Int,
        firstContiguousIndex: Int,
        afterContiguousIndex: Int,
    ): StripArguments? {
        val window = stripWindow(pageIndex, pageCount) ?: return null
        val candidateCount = window.contextEndExclusive - window.contextStart

        if (
            firstContiguousIndex < 0 ||
            afterContiguousIndex < firstContiguousIndex ||
            afterContiguousIndex > candidateCount
        ) {
            return null
        }

        val want = (pageIndex - window.contextStart) - firstContiguousIndex
        val coreFrom = maxOf(
            window.coreStart - window.contextStart,
            firstContiguousIndex,
        ) - firstContiguousIndex
        val coreTo = minOf(
            window.coreEndExclusive - window.contextStart,
            afterContiguousIndex,
        ) - firstContiguousIndex

        if (want !in 0 until (afterContiguousIndex - firstContiguousIndex)) {
            return null
        }

        return StripArguments(
            want = want,
            coreFrom = coreFrom,
            coreTo = coreTo,
            moreAbove = window.contextStart + firstContiguousIndex > 0,
            moreBelow = window.contextStart + afterContiguousIndex < pageCount,
        )
    }

    /**
     * Ascent treats a page as a multi-screen strip when height > width * 4.
     */
    fun isManyScreensTall(width: Int, height: Int): Boolean =
        width > 0 && height.toLong() > width.toLong() * 4L

    /**
     * PageTranslation.keyOf() uses:
     * languageKey + delimiter + chapterId + delimiter + pageIndex
     * + delimiter + encoded image byte count.
     *
     * The delimiter is supplied by the host because it is a StringUtils
     * constant from Ascent and is not part of this extracted file.
     */
    fun pageKey(
        languageKey: String,
        chapterId: Long,
        pageIndex: Int,
        imageByteCount: Int,
        delimiter: String,
    ): String = buildString {
        append(languageKey)
        append(delimiter)
        append(chapterId)
        append(delimiter)
        append(pageIndex)
        append(delimiter)
        append(imageByteCount)
    }
}
