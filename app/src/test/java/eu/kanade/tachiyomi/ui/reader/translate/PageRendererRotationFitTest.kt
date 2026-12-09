package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageRendererRotationFitTest {

    @Test
    fun `caption bounds account for the source slope before drawing`() {
        PageRenderer.rotatedBoundsFit(200f, 120f, 180f, 24f, 30f) shouldBe true
        PageRenderer.rotatedBoundsFit(200f, 60f, 180f, 24f, 30f) shouldBe false
    }

    @Test
    fun `shallow slopes preserve normal text size when projected bounds fit`() {
        PageRenderer.rotatedBoundsFit(200f, 60f, 180f, 24f, 9f) shouldBe true
        PageRenderer.rotatedBoundsFit(200f, 60f, 180f, 24f, 0f) shouldBe true
    }

    @Test
    fun `Arabic translation ignores source slope while other targets preserve it`() {
        PageRenderer.outputRotation("ar", 24f) shouldBe 0f
        PageRenderer.outputRotation("en", 24f) shouldBe 24f
    }

    @Test
    fun `Arabic page text gets a larger readable baseline than Latin`() {
        PageRenderer.commonTextSize(listOf(12f), 800, "ar") shouldBe 25.6f
        PageRenderer.commonTextSize(listOf(12f), 800, "en") shouldBe 19.2f
    }

    @Test
    fun `horizontal captions are not constrained by rotation geometry`() {
        PageRenderer.rotatedBoundsFit(200f, 24f, 180f, 24f, 0f) shouldBe true
    }

}
