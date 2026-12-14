package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

// KMK -->
@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class CloserLookTest {
    private fun line(text: String, confidence: Float? = 0.95f, box: Rect = Rect(0, 0, 100, 20)) =
        TextBlock(box, text, confidence = confidence)

    @Test
    fun `latin text is never doubted by its confidence`() {
        UncertainTextDetector.reasons(line("Hello there", 0.1f), "en").shouldBeEmpty()
    }

    @Test
    fun `quick scout confidence override also reviews Latin text`() {
        UncertainTextDetector.reasons(line("Hello there", 0.72f), "en", 0.85f).isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("Hello there", 0.92f), "en", 0.85f).shouldBeEmpty()
    }

    @Test
    fun `each script has its own confidence floor`() {
        UncertainTextDetector.reasons(line("안녕하세요", 0.55f), "ko").shouldBeEmpty()
        UncertainTextDetector.reasons(line("안녕하세요", 0.45f), "ko").isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("こんにちは", 0.65f), "ja").shouldBeEmpty()
        UncertainTextDetector.reasons(line("こんにちは", 0.55f), "ja").isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("你好吗朋友", 0.65f), "zh").isNotEmpty() shouldBe true
    }

    @Test
    fun `a lookalike mark after kana is doubted`() {
        UncertainTextDetector.looksMisread("そうだl") shouldBe true
        UncertainTextDetector.looksMisread("そうだー") shouldBe false
    }

    @Test
    fun `latin lines with a high stray symbol ratio are doubted`() {
        UncertainTextDetector.hasSuspiciousSymbolRatio("Hi #world%") shouldBe true
        UncertainTextDetector.reasons(line("Hi #world%", 0.99f), "en").isNotEmpty() shouldBe true
        UncertainTextDetector.hasSuspiciousSymbolRatio("Hello there") shouldBe false
    }

    @Test
    fun `brackets holding only lookalike marks are doubted`() {
        UncertainTextDetector.suspectBrackets("そうだ(l)") shouldBe true
        UncertainTextDetector.suspectBrackets("そうだ（笑）") shouldBe false
        UncertainTextDetector.suspectBrackets("そうだ") shouldBe false
    }

    @Test
    fun `the second reading is taken only when clearly better`() {
        val first = line("こんにちほ", 0.55f)
        OcrResultResolver.decide(first, "こんにちは", 0.9f, Script.JAPANESE) shouldBe CloserLookDecision.TAKEN
        // Japanese also takes a clearly surer reading (at least 0.15 more, at least 0.65) that says nearly the same.
        OcrResultResolver.decide(first, "こんにちは", 0.8f, Script.JAPANESE) shouldBe CloserLookDecision.TAKEN
        OcrResultResolver.decide(first, "こんにちは", 0.62f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "こんにちは", 0.8f, Script.KOREAN) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "ありがとう", 0.8f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "hello", 0.95f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "こんにち ほ", 0.5f, Script.JAPANESE) shouldBe CloserLookDecision.AGREED
        OcrResultResolver.decide(first, "は", 0.9f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "は", 0.97f, Script.JAPANESE) shouldBe CloserLookDecision.TAKEN
        OcrResultResolver.decide(line("h", 0.4f), "H", 0.97f, Script.LATIN) shouldBe CloserLookDecision.TAKEN
    }

    @Test
    fun `the crop stops halfway through the gap to a neighbour on the same row`() {
        val box = Rect(100, 100, 200, 130)
        val neighbour = Rect(210, 102, 310, 128)
        val area = TextRegionExtractor.area(line("a", box = box), listOf(box, neighbour), 1000, 1000)!!
        area.right shouldBe (200 + 210 + 1) / 2
        area.left shouldBe 100 - 15
        area.top shouldBe 98
    }

    @Test
    fun `doubted lines are replaced or filled in by PP-OCR`() {
        val confident = listOf(line("fine", 0.9f, Rect(0, 0, 100, 20)))
        val doubted = listOf(line("h3llo", 0.3f, Rect(0, 100, 100, 120)))
        val pp = listOf(
            line("hello", 0.8f, Rect(0, 98, 102, 121)),
            line("new", 0.7f, Rect(0, 300, 100, 320)),
            line("weak", 0.4f, Rect(0, 500, 100, 520)),
        )
        val merged = DoubtedReading.merge(confident, doubted, pp)
        merged.replaced shouldBe 1
        merged.added shouldBe 1
        merged.lines.map { it.text }.sorted() shouldBe listOf("fine", "hello", "new")
    }

    @Test
    fun `confidence doubt follows the line script while stray symbols apply to Latin`() {
        DoubtedReading.isDoubted(line("ok", 0.4f)) shouldBe false
        DoubtedReading.isDoubted(line("안녕하세요", 0.4f)) shouldBe true
        DoubtedReading.isDoubted(line("こんにちは", 0.55f)) shouldBe true
        DoubtedReading.isDoubted(line("你好吗", 0.65f)) shouldBe true
        DoubtedReading.isDoubted(line("a#b%", 0.9f)) shouldBe true
        DoubtedReading.isDoubted(line("Hello there", 0.9f)) shouldBe false
    }
}
// KMK <--
