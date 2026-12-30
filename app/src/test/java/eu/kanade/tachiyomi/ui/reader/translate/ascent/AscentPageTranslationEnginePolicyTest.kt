package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentPageTranslationEnginePolicyTest {

    @Test
    fun testAheadAndNextChapterFormulasMatchAscent() {
        val aheadTier = 3
        val aheadPages = aheadTier * 2 + AscentPageTranslationEngine.BASE_AHEAD_PAGES
        val nextPages = aheadTier + AscentPageTranslationEngine.BASE_NEXT_CHAPTER_PAGES

        aheadPages shouldBe 14
        nextPages shouldBe 7
    }

    @Test
    fun testCacheBudgetsUseOriginalBaseSizesAndTierMultiplier() {
        val multiplier = 1 shl 2.coerceIn(0, 2)
        AscentPageTranslationEngine.PAGE_CACHE_BYTES * multiplier shouldBe 67_108_864
        AscentPageTranslationEngine.PARTIAL_CACHE_BYTES * multiplier shouldBe 50_331_648
    }

    @Test
    fun testStripCoreAndContextContractsStaySeparate() {
        AscentPageTranslationPolicy.CORE_PAGES shouldBe 4
        AscentPageTranslationPolicy.CONTEXT_PAGES shouldBe 1
        AscentPageTranslationPolicy.FOLLOWING_PAGES shouldBe 8
    }
}
