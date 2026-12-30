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
import org.robolectric.junit5.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentShinpoTranslatorAdapterTest {

    @Test
    fun testSinglePageTranslationDelegatesTextAndRendersAscentRegion() = runTest {
        var translatedText = ""
        var renderedCount = 0
        val adapter = adapter(
            recognize = { _, _ -> listOf(recognized("Hello")) },
            translate = { text, _, _ -> translatedText = text; "مرحبا" },
            render = { _, regions ->
                renderedCount = regions.size
                regions.single().translatedText shouldBe "مرحبا"
                true
            },
        )

        val result = adapter.translate(
            image = byteArrayOf(1, 2, 3),
            key = "page-key",
            sourceLanguage = "en",
        )

        translatedText shouldBe "Hello"
        renderedCount shouldBe 1
        result?.toList() shouldBe listOf(9, 8, 7)
    }

    @Test
    fun testStripPreservesContextCoreBoundsAndProgress() = runTest {
        val contexts = mutableListOf<AscentPageOcr.Context>()
        val progressKeys = mutableListOf<String>()
        val adapter = adapter(
            recognize = { image, context ->
                contexts += context
                listOf(recognized("page-" + image[0]))
            },
            translate = { text, _, _ -> "T:$text" },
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

        contexts.size shouldBe 2
        contexts[1].previousImage?.contentEquals(byteArrayOf(0)) shouldBe true
        contexts[1].followingImage?.contentEquals(byteArrayOf(2)) shouldBe true
        contexts[1].want shouldBe 1
        contexts[1].coreFrom shouldBe 1
        contexts[1].coreTo shouldBe 1
        contexts[1].moreAbove shouldBe true
        contexts[1].moreBelow shouldBe true
        progressKeys shouldBe listOf("p0", "p1")
        result?.keys?.toList() shouldBe listOf("p0", "p1")
    }

    @Test
    fun testEmptyOcrResultUsesAscentEmptyImageSentinel() = runTest {
        val adapter = adapter(
            recognize = { _, _ -> emptyList() },
            translate = { _, _, _ -> error("No OCR text should be translated") },
            render = { _, _ -> error("No empty region should be rendered") },
        )

        val result = adapter.translate(byteArrayOf(1), "k", "en")
        result?.isEmpty() shouldBe true
    }

    @Test
    fun testTranslationFailureDoesNotRenderOrReturnPartialPage() = runTest {
        var renderCalls = 0
        val adapter = adapter(
            recognize = { _, _ -> listOf(recognized("text")) },
            translate = { _, _, _ -> null },
            render = { _, _ ->
                renderCalls++
                true
            },
        )

        adapter.translate(byteArrayOf(1), "k", "en") shouldBe null
        renderCalls shouldBe 0
    }

    private fun adapter(
        recognize: suspend (ByteArray, AscentPageOcr.Context) -> List<AscentPageOcr.Region>,
        translate: suspend (String, String, String) -> String?,
        render: (Bitmap, List<AscentRenderRegion>) -> Boolean,
    ) = AscentShinpoTranslatorAdapter(
        ocr = object : AscentPageOcr {
            override suspend fun recognize(
                image: ByteArray,
                context: AscentPageOcr.Context,
            ): List<AscentPageOcr.Region> = recognize(image, context)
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

    private fun recognized(text: String) = AscentPageOcr.Region(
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
    )
}
