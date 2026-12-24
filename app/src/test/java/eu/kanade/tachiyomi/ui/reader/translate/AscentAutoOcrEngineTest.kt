package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentAutoOcrEngineTest {

    private fun page() = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)

    private fun block(left: Int, top: Int, text: String, confidence: Float? = null) =
        TextBlock(Rect(left, top, left + 10, top + 10), text, confidence = confidence)

    private class FakeMlKit(
        private val action: suspend (Bitmap, String) -> List<TextBlock>,
    ) : OcrEngine {
        override val id = "fake-mlkit"
        var calls = 0
        override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
            calls++
            return action(bitmap, sourceLanguage)
        }
    }

    private class FakePaddle(
        private val fullPage: suspend (Bitmap, String) -> List<TextBlock>,
        private val uncovered: suspend (Bitmap, String, List<TextBlock>) -> List<TextBlock>?,
        override val id: String = "fake-ppocr",
    ) : UncoveredOcrEngine {
        var fullPageCalls = 0
        var uncoveredCalls = 0
        var lastExisting: List<TextBlock> = emptyList()
        var lastLanguage: String? = null

        override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
            fullPageCalls++
            lastLanguage = sourceLanguage
            return fullPage(bitmap, sourceLanguage)
        }

        override suspend fun recogniseUncovered(
            bitmap: Bitmap,
            sourceLanguage: String,
            alreadyRead: List<TextBlock>,
        ): List<TextBlock>? {
            uncoveredCalls++
            lastLanguage = sourceLanguage
            lastExisting = alreadyRead
            return uncovered(bitmap, sourceLanguage, alreadyRead)
        }
    }

    @Test
    fun `ML Kit blocks are retained and PP OCR contributes only uncovered regions`() = runBlocking {
        val ml = block(1, 1, "ML text")
        val missed = block(25, 25, "PP missed text")
        val mlKit = FakeMlKit { _, _ -> listOf(ml) }
        val paddle = FakePaddle(
            fullPage = { _, _ -> error("Full-page fallback must not run on a successful partial pass") },
            uncovered = { _, _, existing ->
                assertEquals(listOf(ml), existing)
                listOf(missed)
            },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)

        val sourcePage = page()
        val result = engine.recognise(sourcePage, "en")

        assertEquals(setOf("ML text", "PP missed text"), result.map { it.text }.toSet())
        assertEquals(1, mlKit.calls)
        assertEquals(1, paddle.uncoveredCalls)
        assertEquals(0, paddle.fullPageCalls)
        assertEquals(1, engine.lastDecision?.mlKitBlocks)
        assertEquals(1, engine.lastDecision?.ppOcrBlocks)
        assertTrue(engine.lastDecision?.reason?.contains("1 ML Kit had not read") == true)
    }

    @Test
    fun `empty ML Kit output still gives PP OCR the entire uncovered page`() = runBlocking {
        val recovered = block(18, 18, "PP recovered")
        val mlKit = FakeMlKit { _, _ -> emptyList() }
        val paddle = FakePaddle(
            fullPage = { _, _ -> error("A successful empty ML Kit pass still uses the partial detector path") },
            uncovered = { _, _, alreadyRead ->
                assertEquals(emptyList<TextBlock>(), alreadyRead)
                listOf(recovered)
            },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)

        val result = engine.recognise(page(), "ar")

        assertEquals(listOf("PP recovered"), result.map { it.text })
        assertEquals(1, paddle.uncoveredCalls)
        assertEquals(0, paddle.fullPageCalls)
        assertEquals(0, engine.lastDecision?.mlKitBlocks)
        assertEquals(1, engine.lastDecision?.ppOcrBlocks)
    }

    @Test
    fun `empty ML Kit and empty PP detector results trigger one full-page verification`() = runBlocking {
        val recovered = block(18, 18, "Full-page PP verification")
        val mlKit = FakeMlKit { _, _ -> emptyList() }
        val paddle = FakePaddle(
            fullPage = { _, _ -> listOf(recovered) },
            uncovered = { _, _, alreadyRead ->
                assertEquals(emptyList<TextBlock>(), alreadyRead)
                emptyList()
            },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)

        val result = engine.recognise(page(), "en")

        assertEquals(listOf("Full-page PP verification"), result.map { it.text })
        assertEquals(1, mlKit.calls)
        assertEquals(1, paddle.uncoveredCalls)
        assertEquals(1, paddle.fullPageCalls)
        assertTrue(engine.lastDecision?.failures?.any {
            it.contains("verifying with full-page PP-OCR")
        } == true)
    }

    @Test
    fun `Japanese and Chinese pages use the Manga recogniser for uncovered regions`() = runBlocking {
        val japaneseText = block(1, 1, "こんにちは", confidence = 0.95f)
        val missedCjk = block(25, 25, "世界")
        val mlKit = FakeMlKit { _, _ -> listOf(japaneseText) }
        val latinPp = FakePaddle(
            fullPage = { _, _ -> error("Latin PP-OCR must not be used for a detected CJK page") },
            uncovered = { _, _, _ -> error("Latin PP-OCR must not be used for a detected CJK page") },
        )
        val mangaPp = FakePaddle(
            fullPage = { _, _ -> error("Manga full-page fallback is not expected when the missed-region pass succeeds") },
            uncovered = { _, _, existing ->
                assertEquals(listOf(japaneseText), existing)
                listOf(missedCjk)
            },
            id = "pp-ocrv6-manga-test",
        )
        val engine = AscentAutoOcrEngine(mlKit, latinPp, mangaPp)

        val result = engine.recognise(page(), TranslationLanguages.AUTO)

        assertEquals(setOf("こんにちは", "世界"), result.map { it.text }.toSet())
        assertEquals(1, mangaPp.uncoveredCalls)
        assertEquals(0, mangaPp.fullPageCalls)
        assertEquals(0, latinPp.uncoveredCalls)
        assertEquals(0, latinPp.fullPageCalls)
        assertTrue(engine.lastDecision?.engineId?.contains(mangaPp.id) == true)
    }

    @Test
    fun `CJK lines without confidence are reread while the original is retained when PP OCR finds no replacement`() = runBlocking {
        val japaneseText = block(1, 1, "こんにちは")
        val mlKit = FakeMlKit { _, _ -> listOf(japaneseText) }
        val latinPp = FakePaddle(
            fullPage = { _, _ -> error("Latin PP-OCR must not be selected for a detected CJK page") },
            uncovered = { _, _, _ -> error("Latin PP-OCR must not be selected for a detected CJK page") },
        )
        val mangaPp = FakePaddle(
            fullPage = { _, _ -> error("A successful empty missed-region pass must not trigger full-page OCR") },
            uncovered = { _, _, alreadyRead ->
                assertEquals(emptyList<TextBlock>(), alreadyRead)
                emptyList()
            },
            id = "pp-ocrv6-manga-test",
        )
        val engine = AscentAutoOcrEngine(mlKit, latinPp, mangaPp)

        assertTrue(DoubtedReading.isDoubted(japaneseText, TranslationLanguages.AUTO))
        val result = engine.recognise(page(), TranslationLanguages.AUTO)

        assertEquals(listOf("こんにちは"), result.map { it.text })
        assertEquals(1, mangaPp.uncoveredCalls)
        assertEquals(0, mangaPp.fullPageCalls)
        assertEquals(0, latinPp.uncoveredCalls)
        assertEquals(0, latinPp.fullPageCalls)
    }

    @Test
    fun `CJK language tag selects Manga fallback even when ML Kit has no text`() = runBlocking {
        val recovered = block(18, 18, "漢字")
        val mlKit = FakeMlKit { _, _ -> emptyList() }
        val latinPp = FakePaddle(
            fullPage = { _, _ -> error("Latin PP-OCR must not be selected for Japanese") },
            uncovered = { _, _, _ -> error("Latin PP-OCR must not be selected for Japanese") },
        )
        val mangaPp = FakePaddle(
            fullPage = { _, _ -> error("Manga partial pass should succeed") },
            uncovered = { _, _, _ -> listOf(recovered) },
        )
        val engine = AscentAutoOcrEngine(mlKit, latinPp, mangaPp)

        val result = engine.recognise(page(), "ja-JP")

        assertEquals(listOf("漢字"), result.map { it.text })
        assertEquals(1, mangaPp.uncoveredCalls)
        assertEquals(0, latinPp.uncoveredCalls)
    }

    @Test
    fun `page diagnostics aggregate every regional OCR call`() = runBlocking {
        val mlKit = FakeMlKit { bitmap, _ -> listOf(block(bitmap.width / 2, 1, "ML region")) }
        val paddle = FakePaddle(
            fullPage = { _, _ -> emptyList() },
            uncovered = { _, _, _ -> emptyList() },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)
        val collector = AscentAutoOcrEngine.DiagnosticCollector()
        val sourcePage = page()

        withContext(collector) {
            engine.recognise(sourcePage, "en")
            engine.recognise(sourcePage, "en")
        }

        val summary = collector.summary()
        assertEquals(2, summary?.calls)
        assertEquals(2, summary?.mlKitBlocks)
        assertEquals(0, summary?.ppOcrBlocks)
        assertEquals(1, engine.lastDecision?.calls)
    }

    @Test
    fun `failed PP OCR model load is not reported as a blank page when ML Kit found nothing`() = runBlocking {
        val mlKit = FakeMlKit { _, _ -> emptyList() }
        val paddle = FakePaddle(
            fullPage = { _, _ -> throw IllegalStateException("model download failed") },
            uncovered = { _, _, _ -> null },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)

        val error = try {
            engine.recognise(page(), "ar")
            throw AssertionError("A failed PP-OCR fallback must not be reported as a blank page")
        } catch (expected: PageTranslationException) {
            expected
        }

        org.junit.jupiter.api.Assertions.assertTrue(error.message.orEmpty().contains("model download failed"))
        assertEquals(1, paddle.uncoveredCalls)
        assertEquals(1, paddle.fullPageCalls)
    }

    @Test
    fun `optional module failure uses PP OCR for this page and retries ML Kit on next page`() = runBlocking {
        val mlKit = FakeMlKit { _, _ ->
            if (mlKitCalls++ == 0) throw IllegalStateException("OCR failed: optional module is missing")
            listOf(block(1, 1, "recovered ML"))
        }
        val paddle = FakePaddle(
            fullPage = { _, _ -> listOf(block(20, 20, "PP fallback")) },
            uncovered = { _, _, _ -> emptyList() },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)

        val sourcePage = page()
        val first = engine.recognise(sourcePage, "fr")
        val second = engine.recognise(sourcePage, "fr")

        assertEquals(listOf("PP fallback"), first.map { it.text })
        assertEquals(listOf("recovered ML"), second.map { it.text })
        assertEquals(2, mlKit.calls)
        assertEquals(1, paddle.fullPageCalls)
        assertEquals(1, paddle.uncoveredCalls)
        assertFalse(engine.lastDecision?.failures?.isNotEmpty() == true)
    }

    @Test
    fun `permanent ML Kit failure is remembered and full page PP OCR takes over`() = runBlocking {
        val mlKit = FakeMlKit { _, _ -> throw IllegalStateException("ML Kit runtime failed") }
        val paddle = FakePaddle(
            fullPage = { _, _ -> listOf(block(5, 5, "PP OCR")) },
            uncovered = { _, _, _ -> emptyList() },
        )
        val engine = AscentAutoOcrEngine(mlKit, paddle)

        val sourcePage = page()
        val first = engine.recognise(sourcePage, "ar")
        val second = engine.recognise(sourcePage, "ar")

        assertEquals(listOf("PP OCR"), first.map { it.text })
        assertEquals(listOf("PP OCR"), second.map { it.text })
        assertEquals(1, mlKit.calls)
        assertEquals(2, paddle.fullPageCalls)
        assertTrue(engine.lastDecision?.failures?.any { it.contains("previously marked unavailable") } == true)
    }

    private var mlKitCalls = 0

    @Test
    fun shortDigitOnlyMlKitReadingsAreRereadButLongNumbersAreNot() {
        val mistaken = block(1, 1, "10", confidence = 0.99f)
        val realYear = block(1, 1, "2026", confidence = 0.99f)
        assertTrue(DoubtedReading.isDoubted(mistaken, "en"))
        assertFalse(DoubtedReading.isDoubted(realYear, "en"))
    }

    @Test
    fun highConfidencePpReadingCanReplaceAnAmbiguousShortMlKitNumber() {
        val mistaken = block(1, 1, "10", confidence = 0.99f)
        val corrected = block(1, 1, "TO", confidence = 0.91f)
        val merged = DoubtedReading.merge(
            confident = emptyList(),
            doubted = listOf(mistaken),
            pp = listOf(corrected),
        )
        assertEquals(listOf("TO"), merged.lines.map { it.text })
        assertEquals(1, merged.replaced)
    }

    @Test
    fun shortNewPPReadingAtTheOCRShortTextFloorIsNotDiscarded() {
        val shortLine = block(1, 1, "boss", confidence = 0.42f)
        val merged = DoubtedReading.merge(
            confident = emptyList(),
            doubted = emptyList(),
            pp = listOf(shortLine),
        )

        assertEquals(listOf("boss"), merged.lines.map { it.text })
        assertEquals(1, merged.added)
    }

    @Test
    fun twoAndThreeLetterEnglishTokensUseTheLatinPpRecognizerInAutoMode() = runBlocking {
        val shortWord = block(1, 1, "yes", confidence = 0.35f)
        val mlKit = FakeMlKit { _, _ -> listOf(shortWord) }
        val paddle = FakePaddle(
            fullPage = { _, _ -> error("Successful missed-region pass must not run a full-page fallback") },
            uncovered = { _, _, _ -> emptyList() },
        )
        val result = AscentAutoOcrEngine(mlKit, paddle).recognise(page(), TranslationLanguages.AUTO)

        assertEquals("und-Latn", paddle.lastLanguage)
        assertEquals(listOf("yes"), result.map { it.text })
        assertEquals(1, paddle.uncoveredCalls)
    }

    @Test
    fun autoRoutesAnEnglishOnlyPagesMissedRegionsThroughTheLatinPpRecognizer() = runBlocking {
        val mlKit = FakeMlKit { _, _ ->
            listOf(block(1, 1, "The hero stays close to his boss", confidence = 0.92f))
        }
        val paddle = FakePaddle(
            fullPage = { _, _ -> emptyList() },
            uncovered = { _, _, _ -> listOf(block(25, 25, "missed English word")) },
        )
        val result = AscentAutoOcrEngine(mlKit, paddle).recognise(page(), TranslationLanguages.AUTO)

        assertTrue(result.any { it.text == "missed English word" })
        assertEquals("und-Latn", paddle.lastLanguage)
    }
}
