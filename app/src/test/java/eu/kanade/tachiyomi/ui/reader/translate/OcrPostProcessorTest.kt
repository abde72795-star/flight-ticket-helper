package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OcrPostProcessorTest {

    private fun valid(
        text: String,
        confidence: Float? = null,
        threshold: Float = 0.70f,
        left: Int = 10,
        top: Int = 10,
        right: Int = 40,
        bottom: Int = 30,
    ) = OcrPostProcessor.isValidCandidate(
        text = text,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        pageWidth = 100,
        pageHeight = 1000,
        confidence = confidence,
        confidenceThreshold = threshold,
    )

    @Test
    fun `rejects isolated letters and symbols but retains supported numeric dialogue`() {
        valid("m") shouldBe false
        valid("2", confidence = 0.95f) shouldBe true
        valid("2", confidence = 0.10f) shouldBe false
        valid("!!") shouldBe false
        valid("   ") shouldBe false
    }

    @Test
    fun `keeps complete Latin and Arabic words`() {
        valid("Hello") shouldBe true
        valid("مرحبا") shouldBe true
    }

    @Test
    fun `single CJK glyph is a complete word`() {
        valid("我") shouldBe true
        valid("ア") shouldBe true
        valid("Hi") shouldBe true
    }

    @Test
    fun `narrow CJK and Latin candidates are not rejected by a universal aspect ratio`() {
        OcrPostProcessor.isValidCandidate(
            text = "縦書き",
            left = 10, top = 10, right = 19, bottom = 110,
            pageWidth = 100, pageHeight = 1000,
            confidence = null, confidenceThreshold = 0f,
        ) shouldBe true
        OcrPostProcessor.isValidCandidate(
            text = "thin",
            left = 10, top = 10, right = 16, bottom = 110,
            pageWidth = 100, pageHeight = 1000,
            confidence = null, confidenceThreshold = 0f,
        ) shouldBe true
    }

    @Test
    fun `full OCR selection keeps narrow CJK and Latin candidates for later context checks`() {
        fun accepted(text: String) = OcrPostProcessor.isAcceptedCandidate(
            text = text,
            left = 10,
            top = 10,
            right = 20,
            bottom = 130,
            pageWidth = 100,
            pageHeight = 1000,
            confidence = null,
            confidenceThresholdPercent = 0,
            backgroundIsClean = { true },
        )

        accepted("中文") shouldBe true
        accepted("Latin") shouldBe true
    }

    @Test
    fun `narrow CJK still obeys the background filter`() {
        OcrPostProcessor.isAcceptedCandidate(
            text = "中文",
            left = 10,
            top = 10,
            right = 20,
            bottom = 130,
            pageWidth = 100,
            pageHeight = 1000,
            confidence = null,
            confidenceThresholdPercent = 0,
            backgroundIsClean = { false },
        ) shouldBe false
    }

    @Test
    fun `confidence is enforced only when an engine actually provides it`() {
        valid("Hello", confidence = 0.69f) shouldBe false
        valid("Hello", confidence = 0.70f) shouldBe true
        valid("Hello", confidence = null) shouldBe true
        valid("Hello", confidence = 0f, threshold = 0f) shouldBe true
        valid("Hello", confidence = 0.99f, threshold = 1f) shouldBe false
        valid("Hello", confidence = 1f, threshold = 1f) shouldBe true
    }

    @Test
    fun `long English sentences still obey confidence and geometry validation`() {
        val sentence = "The young hero finally returns to the village after many years"
        OcrPostProcessor.isLongSentence(sentence) shouldBe true
        OcrPostProcessor.isValidCandidate(
            text = sentence, left = 0, top = 10, right = 950, bottom = 30,
            pageWidth = 1000, pageHeight = 1000, confidence = 0.12f, confidenceThreshold = 0.95f,
        ) shouldBe false
        OcrPostProcessor.isValidCandidate(
            text = sentence, left = 0, top = 10, right = 950, bottom = 30,
            pageWidth = 1000, pageHeight = 1000, confidence = 0.99f, confidenceThreshold = 0.95f,
        ) shouldBe true
        OcrPostProcessor.isValidCandidate(
            text = sentence, left = 0, top = 10, right = 950, bottom = 11,
            pageWidth = 1000, pageHeight = 1000, confidence = 0.99f, confidenceThreshold = 0f,
        ) shouldBe false
    }

    @Test
    fun `weak clipped Latin fragments are rejected without dropping ordinary short dialogue`() {
        OcrPostProcessor.isAcceptedCandidate(
            text = "EIVED REPORTS THIS G THAT MANY L FAMILY",
            left = 10, top = 10, right = 90, bottom = 30,
            pageWidth = 100, pageHeight = 1000, confidence = 0.30f,
            confidenceThresholdPercent = 0, backgroundIsClean = { true },
        ) shouldBe false
        OcrPostProcessor.isAcceptedCandidate(
            text = "I SEE A MAN NOW",
            left = 10, top = 10, right = 90, bottom = 30,
            pageWidth = 100, pageHeight = 1000, confidence = 0.70f,
            confidenceThresholdPercent = 0, backgroundIsClean = { true },
        ) shouldBe true
    }

    @Test
    fun `unknown weak two-letter Latin fragments are rejected while dialogue and names survive`() {
        fun accepted(text: String, confidence: Float?) = OcrPostProcessor.isAcceptedCandidate(
            text = text, left = 10, top = 10, right = 60, bottom = 30,
            pageWidth = 100, pageHeight = 1000, confidence = confidence,
            confidenceThresholdPercent = 0, backgroundIsClean = { true },
        )

        accepted("TY", 0.40f) shouldBe false
        accepted("TY", 0.70f) shouldBe true
        accepted("NO", 0.40f) shouldBe true
        accepted("TO", 0.40f) shouldBe true
        accepted("OK", 0.40f) shouldBe true
        accepted("LI", 0.40f) shouldBe true
        accepted("XU", 0.40f) shouldBe true
        accepted("yes", 0.40f) shouldBe true
        accepted("boss", 0.40f) shouldBe true
        accepted("I SEE", 0.40f) shouldBe true
        accepted("TY", null) shouldBe false
    }

    @Test
    fun `short text with weak recognition confidence is still rejected`() {
        OcrPostProcessor.isValidCandidate(
            text = "HELLO", left = 0, top = 10, right = 950, bottom = 20,
            pageWidth = 1000, pageHeight = 1000, confidence = 0.20f, confidenceThreshold = 0.80f,
        ) shouldBe false
    }

    @Test
    fun `long webtoon page uses its shorter dimension for minimum text height`() {
        OcrPostProcessor.isValidCandidate(
            text = "Hello there", left = 10, top = 100, right = 90, bottom = 108,
            pageWidth = 1000, pageHeight = 10000, confidence = null, confidenceThreshold = 0f,
        ) shouldBe true
    }

    @Test
    fun `rejects invalid and out of page rectangles`() {
        valid("Hello", left = 10, right = 10) shouldBe false
        valid("Hello", left = -1) shouldBe false
        valid("Hello", right = 101) shouldBe false
        valid("Hello", top = 0, bottom = 2) shouldBe false
    }

    @Test
    fun `classifies script and vertical direction before applying geometry rules`() {
        val vertical = OcrPostProcessor.classifyCandidate("縦書き", width = 9, height = 100)
        vertical.script shouldBe OcrPostProcessor.CandidateScript.CJK
        vertical.direction shouldBe OcrPostProcessor.CandidateDirection.VERTICAL

        val latin = OcrPostProcessor.classifyCandidate("Hello", width = 80, height = 20)
        latin.script shouldBe OcrPostProcessor.CandidateScript.LATIN
        latin.direction shouldBe OcrPostProcessor.CandidateDirection.HORIZONTAL

        val arabic = OcrPostProcessor.classifyCandidate("مرحبا", width = 70, height = 20)
        arabic.script shouldBe OcrPostProcessor.CandidateScript.ARABIC
        arabic.direction shouldBe OcrPostProcessor.CandidateDirection.HORIZONTAL
    }

    @Test
    fun `raw mode bypasses heuristic filters but keeps coordinate safety`() {
        var backgroundWasChecked = false
        OcrPostProcessor.isAcceptedCandidate(
            text = "thin",
            left = 10, top = 10, right = 12, bottom = 100,
            pageWidth = 100, pageHeight = 1000,
            confidence = 0.05f,
            confidenceThresholdPercent = 99,
            backgroundIsClean = {
                backgroundWasChecked = true
                false
            },
            qualityFiltersEnabled = false,
        ) shouldBe true
        backgroundWasChecked shouldBe false

        OcrPostProcessor.isAcceptedCandidate(
            text = "thin",
            left = -1, top = 10, right = 12, bottom = 100,
            pageWidth = 100, pageHeight = 1000,
            confidence = null,
            confidenceThresholdPercent = 0,
            backgroundIsClean = { true },
            qualityFiltersEnabled = false,
        ) shouldBe false
    }

    @Test
    fun `enabled quality filters independently enforce confidence and background checks`() {
        fun accepted(confidence: Float?, backgroundClean: Boolean) =
            OcrPostProcessor.isAcceptedCandidate(
                text = "Hello", left = 10, top = 10, right = 40, bottom = 30,
                pageWidth = 100, pageHeight = 1000, confidence = confidence,
                confidenceThresholdPercent = 80,
                backgroundIsClean = { backgroundClean }, qualityFiltersEnabled = true,
            )
        accepted(0.20f, true) shouldBe false
        accepted(null, false) shouldBe false
        accepted(null, true) shouldBe true
    }

    @Test
    fun `background filter gets stricter as sensitivity rises`() {
        val disabled = OcrPostProcessor.backgroundStdLimit(0)
        val balanced = OcrPostProcessor.backgroundStdLimit(50)
        val strict = OcrPostProcessor.backgroundStdLimit(100)
        (disabled > balanced) shouldBe true
        (balanced > strict) shouldBe true
        disabled shouldBe 255.0
        strict shouldBe 0.0
        (OcrPostProcessor.backgroundStdLimit(25) > OcrPostProcessor.backgroundStdLimit(50)) shouldBe true
        (OcrPostProcessor.backgroundStdLimit(50) > OcrPostProcessor.backgroundStdLimit(75)) shouldBe true
    }

    @Test
    fun keepsStandaloneLatinIAndAWhileRejectingArbitraryOneLetterNoise() {
        valid("I") shouldBe true
        valid("A") shouldBe true
        valid("X") shouldBe false
    }

    @Test
    fun shortLetteringIsNotHeldToTheFullPageConfidenceThreshold() {
        OcrPostProcessor.isAcceptedCandidate(
            text = "I", left = 10, top = 10, right = 14, bottom = 16,
            pageWidth = 100, pageHeight = 1000, confidence = 0.40f,
            confidenceThresholdPercent = 90, backgroundIsClean = { true },
        ) shouldBe true
        OcrPostProcessor.isAcceptedCandidate(
            text = "HELLO", left = 10, top = 10, right = 60, bottom = 30,
            pageWidth = 100, pageHeight = 1000, confidence = 0.30f,
            confidenceThresholdPercent = 90, backgroundIsClean = { true },
        ) shouldBe false
    }

    @Test
    fun shorterGlyphHeightFloorPreservesSmallDialogue() {
        OcrPostProcessor.isValidCandidate(
            text = "HELLO", left = 10, top = 10, right = 40, bottom = 15,
            pageWidth = 1000, pageHeight = 1000, confidence = null,
            confidenceThreshold = 0f,
        ) shouldBe true
    }

    @Test
    fun commonStandaloneLatinWordsRemainValidButOtherLoneGlyphsNeedHighConfidence() {
        valid("I") shouldBe true
        valid("A") shouldBe true
        valid("i") shouldBe true
        valid("a") shouldBe true
        valid("X") shouldBe false
        valid("n", confidence = 0.95f) shouldBe true
        valid("n", confidence = 0.89f) shouldBe false
    }

    @Test
    fun shortDialogueWordsGetBoundedConfidenceAndOneClearLetterIsRetained() {
        fun accepted(text: String, confidence: Float) = OcrPostProcessor.isAcceptedCandidate(
            text = text, left = 10, top = 10, right = 40, bottom = 30,
            pageWidth = 100, pageHeight = 1000, confidence = confidence,
            confidenceThresholdPercent = 80, backgroundIsClean = { true },
        )
        accepted("yes", 0.40f) shouldBe true
        accepted("boss", 0.40f) shouldBe true
        accepted("thank", 0.40f) shouldBe true
        accepted("i see", 0.40f) shouldBe true
        accepted("boss", 0.30f) shouldBe false
        accepted("n", 0.95f) shouldBe true
        accepted("n", 0.89f) shouldBe false
    }
}
