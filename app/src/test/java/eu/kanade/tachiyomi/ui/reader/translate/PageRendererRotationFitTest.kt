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
    @Test
    fun `restoration uses original OCR boxes rather than fitted translation layout`() {
        val source = android.graphics.Rect(31, 47, 183, 92)
        val block = TranslatedBlock(source, "source", "a much longer translated sentence", readingOrder = 0)
        val boxes = PageRenderer.restorationTextBoxes(listOf(block))

        boxes.size shouldBe 1
        boxes.single().left shouldBe 31
        boxes.single().top shouldBe 47
        boxes.single().right shouldBe 183
        boxes.single().bottom shouldBe 92
        // The returned rectangle is a copy: later renderer/layout mutations cannot alter OCR geometry.
        boxes.single().right = 240
        block.box.right shouldBe 183
    }

}
