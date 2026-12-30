package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentPageTranslationPolicyTest {

    @Test
    fun testAheadCountsPreserveOriginalTierFormulas() {
        AscentPageTranslationPolicy.aheadPages(0) shouldBe 8
        AscentPageTranslationPolicy.aheadPages(2) shouldBe 12
        AscentPageTranslationPolicy.aheadPages(5) shouldBe 18
        AscentPageTranslationPolicy.nextChapterPages(0) shouldBe 4
        AscentPageTranslationPolicy.nextChapterPages(3) shouldBe 7
    }

    @Test
    fun testCoreContextAndFollowUpGroupSizesMatchTheSource() {
        AscentPageTranslationPolicy.CORE_PAGES shouldBe 4
        AscentPageTranslationPolicy.CONTEXT_PAGES shouldBe 1
        AscentPageTranslationPolicy.FOLLOWING_PAGES shouldBe 8
    }

    @Test
    fun testCacheBudgetsScaleWithTheClampedPhoneTier() {
        AscentPageTranslationPolicy.cacheMultiplier(-5) shouldBe 1
        AscentPageTranslationPolicy.cacheMultiplier(0) shouldBe 1
        AscentPageTranslationPolicy.cacheMultiplier(1) shouldBe 2
        AscentPageTranslationPolicy.cacheMultiplier(2) shouldBe 4
        AscentPageTranslationPolicy.cacheMultiplier(9) shouldBe 4

        AscentPageTranslationPolicy.pageCacheBytes(0) shouldBe 16_777_216L
        AscentPageTranslationPolicy.pageCacheBytes(2) shouldBe 67_108_864L
        AscentPageTranslationPolicy.partialCacheBytes(0) shouldBe 12_582_912L
        AscentPageTranslationPolicy.partialCacheBytes(2) shouldBe 50_331_648L
    }

    @Test
    fun testTallPageDetectionUsesAStrictFourTimesHeightRatio() {
        AscentPageTranslationPolicy.manyScreensTall(100, 400) shouldBe false
        AscentPageTranslationPolicy.manyScreensTall(100, 401) shouldBe true
        AscentPageTranslationPolicy.manyScreensTall(0, 500) shouldBe false
        AscentPageTranslationPolicy.manyScreensTall(100, 0) shouldBe false
    }
}
