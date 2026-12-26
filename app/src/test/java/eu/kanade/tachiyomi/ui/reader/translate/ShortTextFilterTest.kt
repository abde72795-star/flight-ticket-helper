package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Short lines must survive the filters when they are read surely, and noise must not. */
class ShortTextFilterTest {

    private fun accepted(text: String, confidence: Float?, width: Int = 30, height: Int = 30, clean: Boolean = true) =
        OcrPostProcessor.isAcceptedCandidate(
            text = text,
            left = 100,
            top = 100,
            right = 100 + width,
            bottom = 100 + height,
            pageWidth = 1000,
            pageHeight = 1500,
            confidence = confidence,
            confidenceThresholdPercent = 60,
            backgroundIsClean = { clean },
        )

    private val sizes = listOf(12 to 14, 30 to 30, 80 to 40)

    @Test
    fun `short words read surely are kept on any background and box size`() {
        for (text in listOf("و", "لا", "I", "a", "IS", "TO", "15", "眠")) {
            for ((width, height) in sizes) {
                for (clean in listOf(true, false)) {
                    accepted(text, 0.95f, width, height, clean) shouldBe true
                }
            }
        }
    }

    @Test
    fun `short words of two letters or one CJK sign keep the low confidence floor`() {
        for (text in listOf("لا", "IS", "TO", "15", "眠")) {
            accepted(text, 0.5f, clean = false) shouldBe true
            accepted(text, 0.2f) shouldBe false
        }
    }

    @Test
    fun `a lone Arabic letter needs a sure and legible reading`() {
        accepted("و", 0.90f) shouldBe true
        accepted("و", 0.7f) shouldBe false
        accepted("و", null) shouldBe false
        accepted("و", Float.NaN) shouldBe false
        accepted("و", 0.99f, width = 8, height = 8) shouldBe false
    }

    @Test
    fun `punctuation and ornaments are never a line of their own`() {
        for (text in listOf("!", "•")) {
            for (confidence in listOf(null, 0.3f, 0.99f)) {
                for (clean in listOf(true, false)) {
                    accepted(text, confidence, clean = clean) shouldBe false
                }
            }
            OcrTextSanitizer.clean(text) shouldBe ""
        }
    }

    @Test
    fun `specks are dropped and real short words are not`() {
        OcrTextSanitizer.isSpeck("•", 8, 8, 0.4f) shouldBe true
        OcrTextSanitizer.isSpeck("و", 30, 30, 0.95f) shouldBe false
        OcrTextSanitizer.isSpeck("I", 8, 20, 0.95f) shouldBe false
    }

    @Test
    fun `short text passes the sanitizer unchanged and digits stay digits`() {
        for (text in listOf("و", "لا", "I", "a", "IS", "TO", "15", "眠")) {
            OcrTextSanitizer.clean(text) shouldBe text
        }
        LatinOcrFixer.fix("15", "en") shouldBe "15"
    }
}
// KMK <--
