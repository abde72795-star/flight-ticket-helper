package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Source-backed scheduling and cache policy extracted from Ascent PageTranslation.
 *
 * Source: dex/ascent-diagnostic-experiment,
 * Ascent_Engine_Extraction/source/com_rlmobile_ascent_reader_app_p016ui_reader_PageTranslation.java.part01.txt
 */
internal object AscentPageTranslationPolicy {
    const val CORE_PAGES = 4
    const val CONTEXT_PAGES = 1
    const val FOLLOWING_PAGES = 8

    const val BASE_AHEAD_PAGES = 8
    const val BASE_NEXT_CHAPTER_PAGES = 4

    const val PAGE_CACHE_BYTES = 16_777_216L
    const val PARTIAL_CACHE_BYTES = 12_582_912L

    /** Ascent uses AheadTier * 2 + 8, without a second clamp here. */
    fun aheadPages(aheadTier: Int): Int = aheadTier * 2 + BASE_AHEAD_PAGES

    /** Ascent uses AheadTier + 4 for pages in the next chapter. */
    fun nextChapterPages(aheadTier: Int): Int = aheadTier + BASE_NEXT_CHAPTER_PAGES

    /** Cache multiplier is 2^clamp(phoneTier, 0, 2). */
    fun cacheMultiplier(phoneTier: Int): Int = 1 shl phoneTier.coerceIn(0, 2)

    fun pageCacheBytes(phoneTier: Int): Long = PAGE_CACHE_BYTES * cacheMultiplier(phoneTier)

    fun partialCacheBytes(phoneTier: Int): Long = PARTIAL_CACHE_BYTES * cacheMultiplier(phoneTier)

    /** Mirrors PageTranslation.manyScreensTall: a positive width and height > width * 4. */
    fun manyScreensTall(width: Int, height: Int): Boolean =
        width > 0 && height.toLong() > width.toLong() * 4L
}
