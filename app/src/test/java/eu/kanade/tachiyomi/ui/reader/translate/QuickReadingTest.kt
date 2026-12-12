package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class QuickReadingTest {

    @Test
    fun `accurate level never keeps the quick reading`() {
        PaddleOcrMath.keepQuickReading("HELLO", 0.99f, 2) shouldBe false
    }

    @Test
    fun `quick reading is kept only above the level threshold`() {
        PaddleOcrMath.keepQuickReading("HELLO THERE", 0.90f, 0) shouldBe true
        PaddleOcrMath.keepQuickReading("HELLO THERE", 0.90f, 1) shouldBe false
        PaddleOcrMath.keepQuickReading("HELLO THERE", 0.98f, 1) shouldBe true
    }

    @Test
    fun `letters against digits and non Latin text are read again`() {
        PaddleOcrMath.isCleanQuickText("B2B") shouldBe false
        PaddleOcrMath.isCleanQuickText("CHAPTER 12") shouldBe true
        PaddleOcrMath.isCleanQuickText("こんにちは") shouldBe false
        PaddleOcrMath.isCleanQuickText("  ") shouldBe false
        PaddleOcrMath.isCleanQuickText("DON'T...") shouldBe true
    }
}
// KMK <--
