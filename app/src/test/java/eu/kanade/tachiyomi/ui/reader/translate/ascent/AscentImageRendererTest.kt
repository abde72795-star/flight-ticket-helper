package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentImageRendererTest {

    @Test
    fun testRendererRestoresAllAcceptedRegionsBeforeDrawingText() {
        val bitmap = Bitmap.createBitmap(180, 80, Bitmap.Config.ARGB_8888)
        val calls = mutableListOf<String>()
        val renderer = AscentImageRenderer { _, region ->
            calls += region.translatedText
            true
        }
        val regions = listOf(
            region("A", RectF(0f, 0f, 80f, 70f)),
            region("B", RectF(90f, 0f, 170f, 70f)),
        )

        val result = renderer.render(bitmap, regions)

        calls shouldBe listOf("A", "B")
        result.restoredRegions shouldBe 2
        result.drawnRegions shouldBe 2
        result.skippedRegions shouldBe 0
        bitmap.recycle()
    }

    @Test
    fun testRendererStillDrawsTranslatedTextWhenBackgroundRemovalReturnsZero() {
        val bitmap = Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888)
        var calls = 0
        val renderer = AscentImageRenderer { _, _ ->
            calls++
            false
        }

        val result = renderer.render(
            bitmap,
            listOf(region("text", RectF(0f, 0f, 90f, 70f))),
        )

        calls shouldBe 1
        result.restoredRegions shouldBe 0
        result.drawnRegions shouldBe 1
        result.skippedRegions shouldBe 0
        bitmap.recycle()
    }

    @Test
    fun testRendererRejectsOutOfPageAndEmptyTextRegions() {
        val bitmap = Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888)
        var restoreCalls = 0
        val renderer = AscentImageRenderer { _, _ ->
            restoreCalls++
            true
        }
        val regions = listOf(
            region("outside", RectF(50f, 0f, 150f, 60f)),
            region("  ", RectF(0f, 0f, 90f, 60f)),
        )

        val result = renderer.render(bitmap, regions)

        restoreCalls shouldBe 0
        result.skippedRegions shouldBe 2
        bitmap.recycle()
    }


    @Test
    fun testRendererUsesOneBatchRestoreHookForTheWholePage() {
        val bitmap = Bitmap.createBitmap(180, 80, Bitmap.Config.ARGB_8888)
        var batchCalls = 0
        var singleCalls = 0
        val restorer = object : AscentBackgroundRestorer {
            override fun restore(bitmap: Bitmap, region: AscentRenderRegion): Boolean {
                singleCalls++
                return true
            }

            override fun restoreAll(bitmap: Bitmap, regions: List<AscentRenderRegion>): Int {
                batchCalls++
                return regions.size
            }
        }
        val renderer = AscentImageRenderer(restorer)

        val result = renderer.render(
            bitmap,
            listOf(
                region("A", RectF(0f, 0f, 80f, 70f)),
                region("B", RectF(90f, 0f, 170f, 70f)),
            ),
        )

        batchCalls shouldBe 1
        singleCalls shouldBe 0
        result.restoredRegions shouldBe 2
        bitmap.recycle()
    }

    @Test
    fun testRendererUsesSourceLayoutConstants() {
        AscentImageRenderer.LINE_SPACING_MULTIPLIER shouldBe 1.05f
        AscentCsbRenderStyle.TEXT_SIZE_SEARCH_ITERATIONS shouldBe 9
        AscentImageRenderer.BREAK_STRATEGY shouldBe 1
        AscentImageRenderer.HYPHENATION_FREQUENCY shouldBe 2
    }

    private fun region(text: String, bounds: RectF) = AscentRenderRegion(
        bounds = bounds,
        translatedText = text,
        rotationDegrees = 7f,
        maximumTextSizePx = 24f,
        minimumTextSizePx = 8f,
        textColor = Color.WHITE,
        outlineColor = Color.BLACK,
        outlineWidthPx = 2f,
        typeface = Typeface.DEFAULT,
        useHyphenation = true,
    )
}
