package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentScreenDistanceTest {

    @Test
    fun testPageDistancePreservesTheOriginalReadingOrder() {
        AscentScreenDistance.fromPageOffset(0) shouldBe 0
        AscentScreenDistance.fromPageOffset(1) shouldBe 5
        AscentScreenDistance.fromPageOffset(-1) shouldBe 3
        AscentScreenDistance.fromPageOffset(2) shouldBe 9
    }

    @Test
    fun testScreenMeasureDistinguishesVisibleAndOffscreenPages() {
        AscentScreenDistance.measure(0, shown = true) shouldBe 0
        AscentScreenDistance.measure(0, shown = false) shouldBe 1
        AscentScreenDistance.measure(2, shown = true) shouldBe 4
        AscentScreenDistance.measure(2, shown = false) shouldBe 5
    }

    @Test
    fun testScreenProgressUsesTheOriginalAsymmetricDistanceCalculation() {
        AscentScreenDistance.fromScreenPosition(0.25f, 0.75f) shouldBe 0
        AscentScreenDistance.fromScreenPosition(0.25f, 0.75f, 0.1f) shouldBe 2
        AscentScreenDistance.fromScreenPosition(0.25f, 0.75f, 0.9f) shouldBe 2
    }

    @Test
    fun testZeroSpanIsClampedAndExtremeDistancesStayBounded() {
        AscentScreenDistance.fromScreenPosition(0.5f, 0.5f, 1f) shouldBe 20_000
    }
}
