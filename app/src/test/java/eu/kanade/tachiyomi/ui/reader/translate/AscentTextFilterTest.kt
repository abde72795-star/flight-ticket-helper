package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentTextFilterTest {

    private fun rejected(text: String, size: Int = 30, typical: Int = 30, cjk: Boolean = true) =
        AscentTextFilter.reason(text, size, typical, cjk) != null

    @Test
    fun `a lone Latin letter on a Chinese page is art`() {
        rejected("i") shouldBe true
        rejected("OK") shouldBe true
        rejected("NEW YORK") shouldBe false
        rejected("OK", cjk = false) shouldBe false
    }

    @Test
    fun `dialogue is kept and marks without letters are not`() {
        rejected("啧……") shouldBe false
        rejected("吃糖") shouldBe false
        rejected("……") shouldBe true
    }

    @Test
    fun `large katakana without punctuation is a drawn sound`() {
        rejected("ドン", size = 80) shouldBe true
        rejected("ドン！", size = 80) shouldBe false
        rejected("ドン") shouldBe false
    }

    @Test
    fun `small scraps and lone furigana are left`() {
        rejected("人", size = 12) shouldBe true
        rejected("なるほど", size = 12) shouldBe true
        rejected("人", size = 30) shouldBe false
    }

    @Test
    fun `a doubtful word or two on the drawing is left unless lettered large`() {
        (AscentTextFilter.weakOnArt("李火", 0.5f, 30, 30, 1200) != null) shouldBe true
        (AscentTextFilter.weakOnArt("李火", 0.9f, 30, 30, 1200) != null) shouldBe false
        (AscentTextFilter.weakOnArt("李火", 0.5f, 200, 30, 1200) != null) shouldBe false
        (AscentTextFilter.weakOnArt("我们现在就走吧", 0.5f, 30, 30, 1200) != null) shouldBe false
    }

    @Test
    fun `the typical size needs six texts`() {
        AscentTextFilter.typicalSize(listOf(10, 20, 30)) shouldBe 0
        AscentTextFilter.typicalSize(listOf(60, 10, 30, 20, 50, 40)) shouldBe 40
    }
}
