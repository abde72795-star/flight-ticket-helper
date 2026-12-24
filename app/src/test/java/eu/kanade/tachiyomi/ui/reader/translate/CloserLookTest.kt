package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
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
    fun `brackets holding only lookalike marks are doubted`() {
        UncertainTextDetector.suspectBrackets("そうだ(l)") shouldBe true
        UncertainTextDetector.suspectBrackets("そうだ（笑）") shouldBe false
        UncertainTextDetector.suspectBrackets("そうだ") shouldBe false
    }

    @Test
    fun `the second reading is taken only when clearly better`() {
        val first = line("こんにちほ", 0.55f)
        OcrResultResolver.decide(first, "こんにちは", 0.9f, Script.JAPANESE) shouldBe CloserLookDecision.TAKEN
        OcrResultResolver.decide(first, "こんにちは", 0.8f, Script.JAPANESE) shouldBe CloserLookDecision.TAKEN
        OcrResultResolver.decide(first, "こんにちは", 0.62f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "こんにちは", 0.8f, Script.KOREAN) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "ありがとう", 0.8f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "hello", 0.95f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "こんにち ほ", 0.5f, Script.JAPANESE) shouldBe CloserLookDecision.AGREED
        OcrResultResolver.decide(first, "は", 0.9f, Script.JAPANESE) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(first, "は", 0.97f, Script.JAPANESE) shouldBe CloserLookDecision.TAKEN
    }

    @Test
    fun weakTwoLetterLatinFragmentCanBeReplacedByAConfidentExpandedCropRead() {
        val original = line("TY", 0.40f)
        OcrResultResolver.decide(original, "WHAT?!", 0.80f, Script.LATIN) shouldBe CloserLookDecision.TAKEN
        OcrResultResolver.decide(original, "TY", 0.40f, Script.LATIN) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(original, "TY", 0.80f, Script.LATIN) shouldBe CloserLookDecision.KEPT
        OcrResultResolver.decide(original, "TY", 0.96f, Script.LATIN) shouldBe CloserLookDecision.AGREED
        OcrResultResolver.decide(line("NO", 0.40f), "NO", 0.80f, Script.LATIN) shouldBe CloserLookDecision.AGREED
        OcrResultResolver.decide(original, "WHAT?!", 0.70f, Script.LATIN) shouldBe CloserLookDecision.KEPT
    }

    @Test
    fun weakTwoLetterLatinReadsGetMoreHorizontalContextWithoutCrossingNeighbourRows() {
        val box = Rect(100, 100, 150, 130)
        val alone = TextRegionExtractor.area(
            line("TY", box = box),
            listOf(box),
            1000,
            1000,
            expandShortLatin = true,
        )!!
        alone.left shouldBe 37
        alone.right shouldBe 213
        alone.top shouldBe 98

        val neighbour = Rect(220, 102, 270, 128)
        val bounded = TextRegionExtractor.area(
            line("TY", box = box),
            listOf(box, neighbour),
            1000,
            1000,
            expandShortLatin = true,
        )!!
        bounded.right shouldBe (150 + 220 + 1) / 2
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

    private class FakeOcrEngine(
        override val id: String,
        private val result: List<TextBlock>,
    ) : OcrEngine {
        var calls = 0
        override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
            calls++
            return result
        }
    }

    @Test
    fun `weak non-empty two-letter PP reads retry ML Kit on the expanded crop`() {
        runBlocking {
            val page = Bitmap.createBitmap(240, 140, Bitmap.Config.ARGB_8888)
            try {
                for (ppConfidence in listOf(0.40f, 0.80f)) {
                    val pp = FakeOcrEngine(
                        "pp-ocrv5-test",
                        listOf(TextBlock(Rect(10, 10, 60, 30), "TY", confidence = ppConfidence)),
                    )
                    val mlKit = FakeOcrEngine(
                        "mlkit-crop-fallback",
                        listOf(TextBlock(Rect(30, 20, 130, 60), "WHAT?!", confidence = 0.80f)),
                    )
                    val original = line("TY", 0.40f, Rect(80, 55, 130, 85))
                    val closer = CloserLook(
                        primaryId = "mlkit-primary",
                        secondary = pp,
                        language = "en",
                        maxPixels = 2_000_000L,
                        timeMs = 5_000L,
                        fallback = mlKit,
                    )

                    val result = closer.refine(page, listOf(original)) {}

                    result.single().text shouldBe "WHAT?!"
                    pp.calls shouldBe 1
                    mlKit.calls shouldBe 1
                    closer.entries.single().readStatus shouldBe "secondary-weak-short-latin-fallback-read"
                }
            } finally {
                page.recycle()
            }
        }
    }

    @Test
    fun `empty fallback reads are explicit in diagnostics and preserve the original line`() {
        val report = CloserLookEntry(
            primaryEngine = "mlkit",
            originalText = "Hello",
            originalConfidence = 0.40f,
            box = Rect(1, 2, 30, 20),
            reasons = listOf("short Latin low confidence"),
            secondaryEngine = "mlkit-fallback",
            newText = null,
            newConfidence = 0f,
            decision = CloserLookDecision.KEPT,
            ms = 12,
            readStatus = "secondary-empty-fallback-empty",
        ).asReportLine()

        report.contains("read_status=secondary-empty-fallback-empty") shouldBe true
        report.contains("original_retained=true") shouldBe true
    }

    @Test
    fun `empty PP detector result retries the enlarged crop with ML Kit`() {
        runBlocking {
            val page = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            try {
                val pp = FakeOcrEngine("pp-ocrv5-test", emptyList())
                val mlKit = FakeOcrEngine(
                    "mlkit-crop-fallback",
                    listOf(TextBlock(Rect(10, 10, 80, 30), "TO", confidence = 0.88f)),
                )
                val original = line("10", 0.99f, Rect(50, 40, 100, 60))

                val result = CloserLook(
                    primaryId = "mlkit-primary",
                    secondary = pp,
                    language = "auto",
                    maxPixels = 2_000_000L,
                    timeMs = 5_000L,
                    fallback = mlKit,
                ).refine(page, listOf(original)) {}

                result.single().text shouldBe "TO"
                pp.calls shouldBe 1
                mlKit.calls shouldBe 1
            } finally {
                page.recycle()
            }
        }
    }

    @Test
    fun `doubted lines are replaced or filled in by PP-OCR`() {
        val confident = listOf(line("fine", 0.9f, Rect(0, 0, 100, 20)))
        val doubted = listOf(line("h3llo", 0.3f, Rect(0, 100, 100, 120)))
        val pp = listOf(
            line("hello", 0.8f, Rect(0, 98, 102, 121)),
            line("new", 0.7f, Rect(0, 300, 100, 320)),
            line("weak", 0.39f, Rect(0, 500, 100, 520)),
        )
        val merged = DoubtedReading.merge(confident, doubted, pp)
        merged.replaced shouldBe 1
        merged.added shouldBe 1
        merged.lines.map { it.text }.sorted() shouldBe listOf("fine", "hello", "new")
    }

    @Test
    fun `CJK confidence floors and Latin stray symbol ratios mark only suspicious lines`() {
        DoubtedReading.isDoubted(line("ok", 0.4f), "ja") shouldBe true
        DoubtedReading.isDoubted(line("a#b%", 0.9f), "en") shouldBe true
        DoubtedReading.isDoubted(line("\$&@#", 0.9f), "en") shouldBe true
        DoubtedReading.isDoubted(line("Hello there", 0.9f), "en") shouldBe false
        DoubtedReading.isDoubted(line("ok", 0.4f), "en") shouldBe true
        DoubtedReading.isDoubted(line("ok", 0.8f), "en") shouldBe false
    }

    @Test
    fun shortDigitOnlyLatinTokensAreRecheckedWithoutALatinConfidenceFloor() {
        UncertainTextDetector.reasons(line("10", 0.99f), "en").contains("short numeric lookalike") shouldBe true
        UncertainTextDetector.reasons(line("2026", 0.99f), "en").shouldBeEmpty()
        UncertainTextDetector.reasons(line("TO", 0.99f), "en").shouldBeEmpty()
    }

    @Test
    fun validSecondReadingCanCorrectAShortNumericLookalike() {
        val original = line("10", 0.99f)
        OcrResultResolver.decide(original, "TO", 0.88f, Script.OTHER) shouldBe CloserLookDecision.TAKEN
        OcrResultResolver.decide(original, "10", 0.99f, Script.OTHER) shouldBe CloserLookDecision.AGREED
    }

    @Test
    fun shortDialogueTriggersSecondLookWithoutRetestingOrdinaryTwoWordText() {
        listOf("yes", "boss", "thank").forEach { word ->
            UncertainTextDetector.reasons(line(word, 0.50f), "auto").isNotEmpty() shouldBe true
            UncertainTextDetector.reasons(line(word, 0.80f), "auto").shouldBeEmpty()
        }
        UncertainTextDetector.reasons(line("i see", 0.50f), "auto").isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("n no", 0.50f), "auto").isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("ML text", null), "auto").shouldBeEmpty()
        UncertainTextDetector.reasons(line("ML text", 0.40f), "auto").shouldBeEmpty()
    }

    @Test
    fun shortLowConfidenceLatinWordsAndPhrasesAreSentForASecondLook() {
        listOf("yes", "boss", "thank").forEach { word ->
            UncertainTextDetector.reasons(line(word, 0.50f), "auto").isNotEmpty() shouldBe true
            UncertainTextDetector.reasons(line(word, 0.80f), "auto").shouldBeEmpty()
        }
        UncertainTextDetector.reasons(line("i see", 0.50f), "auto").isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("i see", 0.80f), "auto").shouldBeEmpty()
        UncertainTextDetector.reasons(line("n no", 0.50f), "auto").isNotEmpty() shouldBe true
        UncertainTextDetector.reasons(line("ML text", null), "auto").shouldBeEmpty()
        UncertainTextDetector.reasons(line("ML text", 0.40f), "auto").shouldBeEmpty()
        DoubtedReading.isDoubted(line("boss", 0.50f), "auto") shouldBe true
        DoubtedReading.isDoubted(line("boss", 0.90f), "auto") shouldBe false
    }

    @Test
    fun shortNumericTokensAreReconsideredWithoutRewritingGenuineLongerNumbers() {
        UncertainTextDetector.reasons(line("10", 0.99f), "auto").isNotEmpty() shouldBe true
        DoubtedReading.isDoubted(line("10", 0.99f), "auto") shouldBe true
        DoubtedReading.isDoubted(line("2026", 0.99f), "auto") shouldBe false
    }

    @Test
    fun `short unsure marks of mixed capitals are stray, real words are not`() {
        OcrResultResolver.isStrayMarks(line("TBGSso", 0.28f)) shouldBe true
        OcrResultResolver.isStrayMarks(line("TBGSso", 0.60f)) shouldBe false
        OcrResultResolver.isStrayMarks(line("Hello", 0.28f)) shouldBe false
        OcrResultResolver.isStrayMarks(line("DONE", 0.28f)) shouldBe false
        OcrResultResolver.isStrayMarks(line("I'VE NEVER", 0.28f)) shouldBe false
        OcrResultResolver.isStrayMarks(line("TBGSso", null)) shouldBe false
    }

    @Test
    fun `an unsure token of letters with a digit among them is noise, a surer or plain one is not`() {
        OcrResultResolver.isStrayMarks(line("HESAEADG3", 0.24f)) shouldBe true
        OcrResultResolver.isUnsureDigitNoise(line("HESAEADG3", 0.24f)) shouldBe true
        OcrResultResolver.isUnsureDigitNoise(line("HESAEADG3", 0.80f)) shouldBe false
        OcrResultResolver.isUnsureDigitNoise(line("HESAEADG3", null)) shouldBe false
        OcrResultResolver.isUnsureDigitNoise(line("DONE", 0.24f)) shouldBe false
        OcrResultResolver.isUnsureDigitNoise(line("R2D2", 0.24f)) shouldBe false
        OcrResultResolver.isUnsureDigitNoise(line("500", 0.24f)) shouldBe false
        OcrResultResolver.isUnsureDigitNoise(line("I HAVE 3", 0.24f)) shouldBe false
    }

    @Test
    fun `a line that is only a web address is a watermark, dialogue naming a site is not`() {
        OcrResultResolver.isWebAddress("QIMANHWL.COM") shouldBe true
        OcrResultResolver.isWebAddress(" www.example-scans.net/read ") shouldBe true
        OcrResultResolver.isWebAddress("VISIT QIMANHWL.COM") shouldBe false
        OcrResultResolver.isWebAddress("THAT.IS ALL") shouldBe false
        OcrResultResolver.isWebAddress("OKAY.") shouldBe false
        OcrResultResolver.isWebAddress("3.5") shouldBe false
    }
}
// KMK <--
