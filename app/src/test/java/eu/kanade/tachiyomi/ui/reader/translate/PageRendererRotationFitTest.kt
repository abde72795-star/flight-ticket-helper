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
    fun `horizontal captions are not constrained by rotation geometry`() {
        PageRenderer.rotatedBoundsFit(200f, 24f, 180f, 24f, 0f) shouldBe true
    }

}
