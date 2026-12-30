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
class AscentPaddleRunnerAdapterTest {

    @Test
    fun testAdapterDecodesBitmapPassesArgbPixelsAndMapsRegions() = runTest {
        var receivedPixels = intArrayOf()
        var receivedWidth = 0
        var receivedHeight = 0
        var receivedLanguage: AscentOcrModelRegistry.Language? = null
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        bitmap.setPixel(0, 0, Color.RED)
        bitmap.setPixel(1, 0, Color.GREEN)
        bitmap.setPixel(0, 1, Color.BLUE)
        bitmap.setPixel(1, 1, Color.WHITE)

        val pageRecognizer = AscentPaddlePageRecognizer { pixels, width, height, language ->
            receivedPixels = pixels
            receivedWidth = width
            receivedHeight = height
            receivedLanguage = language
            val region = AscentOcrRegion(
                pixels = pixels,
                width = width,
                height = height,
                quadrilateral = doubleArrayOf(0.0, 0.0, 2.0, 0.0, 2.0, 2.0, 0.0, 2.0),
                alreadyRotated = false,
            )
            val detection = AscentDetectorOcrPipeline.Detection(
                input = AscentDetectorPostprocessor.InputShape(2, 2, 64, 64, false),
                outputWidth = 1,
                outputHeight = 1,
                probabilities = floatArrayOf(1f),
                runs = emptyList(),
                components = emptyList(),
            )
            AscentPaddlePageOcrEngine.PageResult(
                detector = detection,
                texts = listOf(
                    AscentPaddlePageOcrEngine.DetectedText(
                        text = "A",
                        confidence = 0.9f,
                        quadrilateral = intArrayOf(0, 0, 2, 0, 2, 2, 0, 2),
                        region = region,
                    ),
                ),
                rejectedContours = 0,
                cropFailures = 0,
            )
        }

        val adapter = AscentPaddleRunnerAdapter(
            imageCodec = object : AscentTranslationImageCodec {
                override fun decode(image: ByteArray): Bitmap = bitmap
                override fun encode(bitmap: Bitmap): ByteArray = byteArrayOf()
            },
            recognizerForLanguage = { pageRecognizer },
            renderRegionFactory = AscentOcrRenderRegionFactory {
                AscentRenderRegion(
                    bounds = RectF(0f, 0f, 2f, 2f),
                    translatedText = it.text,
                    rotationDegrees = 0f,
                    maximumTextSizePx = 12f,
                    minimumTextSizePx = 6f,
                    textColor = Color.WHITE,
                    outlineColor = Color.BLACK,
                    outlineWidthPx = 1f,
                    typeface = Typeface.DEFAULT,
                )
            },
        )

        val regions = adapter.recognize(
            image = byteArrayOf(1),
            language = AscentOcrModelRegistry.Language.LATIN,
        )
        regions?.size shouldBe 1
        regions?.single()?.sourceText shouldBe "A"
        receivedWidth shouldBe 2
        receivedHeight shouldBe 2
        receivedLanguage shouldBe AscentOcrModelRegistry.Language.LATIN
        receivedPixels.toList() shouldBe listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE)
    }

    @Test
    fun testTransparentPngIsSkippedBeforeRunningThePageRecognizer() = runTest {
        var recognizerCalls = 0
        var recognizerSelections = 0
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
        }
        val image = ByteArray(26).apply {
            this[0] = 0x89.toByte()
            this[1] = 0x50
            this[2] = 0x4e
            this[3] = 0x47
            this[12] = 0x49
            this[13] = 0x48
            this[14] = 0x44
            this[15] = 0x52
            this[25] = 6
        }
        val adapter = AscentPaddleRunnerAdapter(
            imageCodec = object : AscentTranslationImageCodec {
                override fun decode(image: ByteArray): Bitmap = bitmap
                override fun encode(bitmap: Bitmap): ByteArray = byteArrayOf()
            },
            recognizerForLanguage = {
                recognizerSelections++
                AscentPaddlePageRecognizer { _, _, _, _ ->
                    recognizerCalls++
                    error("Transparent pages must be skipped before detector invocation")
                }
            },
            renderRegionFactory = AscentOcrRenderRegionFactory { error("No text region expected") },
        )

        val result = adapter.recognize(image, AscentOcrModelRegistry.Language.LATIN)
        result shouldBe emptyList()
        recognizerCalls shouldBe 0
        recognizerSelections shouldBe 0
        bitmap.isRecycled shouldBe true
    }

    @Test
    fun testAdapterReturnsNullWhenLanguageRecognizerIsUnavailable() = runTest {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val adapter = AscentPaddleRunnerAdapter(
            imageCodec = object : AscentTranslationImageCodec {
                override fun decode(image: ByteArray): Bitmap = bitmap
                override fun encode(bitmap: Bitmap): ByteArray = error("Must not encode")
            },
            recognizerForLanguage = { null },
            renderRegionFactory = AscentOcrRenderRegionFactory { error("No region expected") },
        )

        adapter.recognize(
            image = byteArrayOf(1),
            language = AscentOcrModelRegistry.Language.LATIN,
        ) shouldBe null
        bitmap.isRecycled shouldBe true
    }
}
