package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class TextLayoutTest {

    @Test
    fun `horizontal rows preserve Latin left to right and Arabic right to left order`() {
        val blocks = listOf(
            TextBlock(Rect(10, 10, 60, 30), "Left"),
            TextBlock(Rect(100, 10, 150, 30), "Right"),
            TextBlock(Rect(10, 60, 60, 80), "يسار"),
            TextBlock(Rect(100, 60, 150, 80), "يمين"),
        )

        TextLayout.orderBlocks(blocks).map { it.text } shouldBe listOf("Left", "Right", "يمين", "يسار")
    }

    @Test
    fun `Japanese horizontal rows retain manga right to left order`() {
        val blocks = listOf(
            TextBlock(Rect(10, 10, 60, 30), "左の文"),
            TextBlock(Rect(100, 10, 150, 30), "右の文"),
        )

        TextLayout.orderBlocks(blocks).map { it.text } shouldBe listOf("右の文", "左の文")
    }

    @Test
    fun `adjacent CJK and Latin fragments preserve their word boundary`() {
        val fragments = listOf(
            TextBlock(Rect(10, 10, 50, 30), "你好"),
            TextBlock(Rect(55, 10, 105, 30), "friend"),
        )

        val merged = TextLayout.mergeLines(fragments)

        merged.size shouldBe 1
        merged.single().text shouldBe "你好 friend"
    }

    @Test
    fun `stacked dialogue lines join in their original top to bottom order`() {
        val lines = listOf(
            TextBlock(Rect(10, 10, 110, 30), "First line"),
            TextBlock(Rect(20, 34, 100, 54), "Second line"),
        )

        val merged = TextLayout.mergeLines(lines, joinStacked = true)

        merged.size shouldBe 1
        merged.single().text shouldBe "First line\nSecond line"
    }

    @Test
    fun `vertical CJK columns merge right to left`() {
        val left = TextBlock(Rect(100, 50, 140, 250), "我们回家")
        val right = TextBlock(Rect(150, 50, 190, 250), "今天晚上")

        val merged = TextLayout.mergeVerticalColumns(
            TextLayout.mergeLines(listOf(left, right), joinStacked = true),
        )

        merged.map { it.text } shouldBe listOf("今天晚上我们回家")
    }


    @Test
    fun `horizontal line grouping preserves Lens word geometry`() {
        val first = OcrWordBox("你好", "", Rect(10, 10, 45, 30))
        val second = OcrWordBox("friend", "", Rect(55, 10, 100, 30))
        val merged = TextLayout.mergeLines(
            listOf(
                TextBlock(Rect(10, 10, 50, 30), "你好", wordBoxes = listOf(first)),
                TextBlock(Rect(55, 10, 105, 30), "friend", wordBoxes = listOf(second)),
            ),
        )

        merged.single().wordBoxes.map { it.text } shouldBe listOf("你好", "friend")
        merged.single().wordBoxes.map { it.box.left } shouldBe listOf(10, 55)
    }

    @Test
    fun `vertical column grouping preserves Lens word geometry`() {
        val left = OcrWordBox("我们", "", Rect(100, 50, 140, 250))
        val right = OcrWordBox("今天", "", Rect(150, 50, 190, 250))
        val merged = TextLayout.mergeVerticalColumns(
            TextLayout.mergeLines(
                listOf(
                    TextBlock(Rect(100, 50, 140, 250), "我们", wordBoxes = listOf(left)),
                    TextBlock(Rect(150, 50, 190, 250), "今天", wordBoxes = listOf(right)),
                ),
                joinStacked = true,
            ),
        )

        merged.single().wordBoxes.map { it.text } shouldBe listOf("今天", "我们")
    }

    @Test
    fun `translation normalization keeps CJK compact and mixed scripts readable`() {
        TextLayout.normalizeForTranslation("你好世界\n朋友") shouldBe "你好世界朋友"
        TextLayout.normalizeForTranslation("你好世界\nHello") shouldBe "你好世界 Hello"
        TextLayout.normalizeForTranslation("Hello\n你好世界") shouldBe "Hello 你好世界"
        TextLayout.normalizeForTranslation("Hello\n, world") shouldBe "Hello, world"
    }

    @Test
    fun `aggregate confidence is weighted by recognised character count`() {
        TextLayout.aggregateTextConfidence(listOf("NO" to 0.6f, "YES" to 0.8f)) shouldBe 0.72f
    }
}
