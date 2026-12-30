package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentShinpoTranslatorAdapterTest {

    @Test
    fun testSingleTranslateUsesOnePageStripContractAndAscentRenderer() = runTest {
        var ocrCalls = 0
        var translatedText = ""
        var renderedCount = 0
        val adapter = adapter(
            recognize = { request ->
                ocrCalls++
                request.keys shouldBe listOf("page-key")
                listOf(pageRegions("page-key", "Hello"))
            },
            translate = { texts, _, _ -> translatedText = texts.single(); listOf("مرحبا") },
            render = { _, regions ->
                renderedCount = regions.size
                regions.single().translatedText shouldBe "مرحبا"
                true
            },
        )

        val result = adapter.translate(byteArrayOf(1, 2, 3), "page-key", "en")

        ocrCalls shouldBe 1
        translatedText shouldBe "Hello"
        renderedCount shouldBe 1
        result?.toList() shouldBe listOf(9, 8, 7)
    }

    @Test
    fun testTranslateStripMakesOneOcrCallForWholeGroupAndPreservesMetadata() = runTest {
        var ocrCalls = 0
        var captured: AscentPageOcr.StripRequest? = null
        var translatedBatch = emptyList<String>()
        val progressKeys = mutableListOf<String>()
        val adapter = adapter(
            recognize = { request ->
                ocrCalls++
                captured = request
                request.keys.map { key -> pageRegions(key, "text:$key") }
            },
            translate = { texts, _, _ ->
                translatedBatch = texts
                texts.map { "T:$it" }
            },
            render = { _, _ -> true },
        )
        val progress = object : AscentPageTranslator.Progress {
            override fun readingAt(): Float = 0f
            override fun wanted(part: Float): Boolean = true
            override fun soFar(key: String, image: ByteArray) {
                progressKeys += key
            }
        }

        val result = adapter.translateStrip(
            keys = listOf("p0", "p1"),
            images = listOf(byteArrayOf(0), byteArrayOf(1)),
            want = 1,
            coreFrom = 1,
            coreTo = 1,
            sourceLanguage = "ja",
            targetLanguage = "ar",
            moreAbove = true,
            moreBelow = false,
            progress = progress,
            nextKeys = listOf("p2"),
            nextImages = listOf(byteArrayOf(2)),
        )

        ocrCalls shouldBe 1
        translatedBatch shouldBe listOf("text:p0", "text:p1")
        captured?.keys shouldBe listOf("p0", "p1")
        captured?.want shouldBe 1
        captured?.coreFrom shouldBe 1
        captured?.coreTo shouldBe 1
        captured?.moreAbove shouldBe true
        captured?.moreBelow shouldBe false
        captured?.nextKeys shouldBe listOf("p2")
        captured?.nextImages?.single()?.toList() shouldBe listOf(2)
        progressKeys shouldBe listOf("p0", "p1")
        result?.keys?.toList() shouldBe listOf("p0", "p1")
    }

    @Test
    fun testEmptyOcrResultUsesAscentEmptyImageSentinel() = runTest {
        val adapter = adapter(
            recognize = { emptyList() },
            translate = { _, _, _ -> error("No OCR text should be translated") },
            render = { _, _ -> error("No empty region should be rendered") },
        )
        adapter.translate(byteArrayOf(1), "k", "en")?.isEmpty() shouldBe true
    }

    @Test
    fun testTranslationFailureDoesNotRenderPartialPage() = runTest {
        var renderCalls = 0
        val adapter = adapter(
            recognize = { listOf(pageRegions("k", "text")) },
            translate = { _, _, _ -> null },
            render = { _, _ -> renderCalls++; true },
        )
        adapter.translate(byteArrayOf(1), "k", "en") shouldBe null
        renderCalls shouldBe 0
    }

    private fun adapter(
        recognize: suspend (AscentPageOcr.StripRequest) -> List<AscentPageOcr.PageRegions>,
        translate: suspend (List<String>, String, String) -> List<String>?,
        render: (Bitmap, List<AscentRenderRegion>) -> Boolean,
    ) = AscentShinpoTranslatorAdapter(
        ocr = object : AscentPageOcr {
            override suspend fun recognizeStrip(
                request: AscentPageOcr.StripRequest,
            ): List<AscentPageOcr.PageRegions> = recognize(request)
        },
        imageCodec = object : AscentTranslationImageCodec {
            override fun decode(image: ByteArray): Bitmap =
                Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)

            override fun encode(bitmap: Bitmap): ByteArray = byteArrayOf(9, 8, 7)
        },
        textTranslation = ShinpoTextTranslation(translate),
        renderPage = render,
        currentTargetLanguage = { "ar" },
    )

    private fun pageRegions(key: String, text: String) = AscentPageOcr.PageRegions(
        key = key,
        regions = listOf(
            AscentPageOcr.Region(
                sourceText = text,
                renderRegion = AscentRenderRegion(
                    bounds = RectF(0f, 0f, 18f, 18f),
                    translatedText = text,
                    rotationDegrees = 0f,
                    maximumTextSizePx = 16f,
                    minimumTextSizePx = 8f,
                    textColor = Color.WHITE,
                    outlineColor = Color.BLACK,
                    outlineWidthPx = 1f,
                    typeface = Typeface.DEFAULT,
                ),
            ),
        ),
    )
}
