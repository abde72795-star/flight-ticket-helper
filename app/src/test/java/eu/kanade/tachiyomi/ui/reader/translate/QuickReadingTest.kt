package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class QuickReadingTest {

    @Test
    fun `accurate level keeps the quick reading only above 0_97`() {
        PaddleOcrMath.keepQuickReading("HELLO", 0.99f, 2) shouldBe true
        PaddleOcrMath.keepQuickReading("HELLO", 0.96f, 2) shouldBe false
    }

    @Test
    fun `each level reads with the engine chain Ascent uses`() {
        ReadingMode.forLevel(0, "en") shouldBe ReadingMode.ML_KIT
        ReadingMode.forLevel(1, "en") shouldBe ReadingMode.PP_TINY
        ReadingMode.forLevel(1, "zh") shouldBe ReadingMode.PP_TINY
        ReadingMode.forLevel(1, "ja") shouldBe ReadingMode.ML_PLUS_PP
        ReadingMode.forLevel(1, "ko") shouldBe ReadingMode.ML_PLUS_PP
        ReadingMode.forLevel(2, "ja") shouldBe ReadingMode.PP_FAST
    }

    @Test
    fun `quick reading is kept only above the level threshold`() {
        PaddleOcrMath.keepQuickReading("HELLO THERE", 0.90f, 0) shouldBe true
        PaddleOcrMath.keepQuickReading("HELLO THERE", 0.80f, 1) shouldBe false
        PaddleOcrMath.keepQuickReading("HELLO THERE", 0.90f, 1) shouldBe true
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
