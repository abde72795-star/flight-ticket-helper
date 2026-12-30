package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class AscentCsbSpeckCleanupTest {

    private fun geometry(size: Int): AscentCsbScanlineGeometry =
        AscentCsbScanlineGeometry(
            bounds = Rect(0, 0, size, size),
            pageOffset = 0,
            topByX = IntArray(size) { 0 },
            bottomByX = IntArray(size) { size - 1 },
            minXByRow = (0 until size).associateWith { 0 },
            maxXByRow = (0 until size).associateWith { size },
            rowXSegments = emptyMap(),
        )

    @Test
    fun testInteriorOnePixelSpeckUsesInjectedSourceColorSelector() {
        val background = Color.rgb(119, 119, 119)
        val speck = Color.BLACK
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background)
        bitmap.setPixel(2, 2, speck)

        val cleanup = AscentCsbSpeckCleanup { _, candidates ->
            if (candidates.isEmpty()) null else background
        }

        val result = cleanup.clean(
            AscentCsbSpeckCleanup.Request(
                bitmap = bitmap,
                area = Rect(0, 0, 20, 20),
                lineScale = 10,
                backgroundColor = background,
                outerRects = listOf(Rect(0, 0, 20, 20)),
                innerRects = listOf(Rect(5, 5, 15, 15)),
                scanlineRects = emptyList(),
                scanlineGeometry = geometry(20),
            ),
        )

        assertEquals(1, result.acceptedComponents)
        assertEquals(1, result.cleanedPixels)
        assertEquals(background, bitmap.getPixel(2, 2))
        bitmap.recycle()
    }

    @Test
    fun testComponentTouchingTheRepairAreaEdgeIsNotRemoved() {
        val background = Color.rgb(119, 119, 119)
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background)
        bitmap.setPixel(0, 0, Color.BLACK)

        val cleanup = AscentCsbSpeckCleanup { _, _ -> background }
        val result = cleanup.clean(
            AscentCsbSpeckCleanup.Request(
                bitmap = bitmap,
                area = Rect(0, 0, 20, 20),
                lineScale = 10,
                backgroundColor = background,
                outerRects = listOf(Rect(0, 0, 20, 20)),
                innerRects = listOf(Rect(5, 5, 15, 15)),
                scanlineRects = emptyList(),
                scanlineGeometry = geometry(20),
            ),
        )

        assertEquals(0, result.cleanedPixels)
        assertEquals(Color.BLACK, bitmap.getPixel(0, 0))
        bitmap.recycle()
    }

    @Test
    fun testMoreThanTwelveComponentsAbortsWithoutPartiallyWritingPixels() {
        val background = Color.rgb(119, 119, 119)
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background)
        val original = ArrayList<Int>()
        for (y in 4..28 step 4) {
            for (x in 4..28 step 4) {
                bitmap.setPixel(x, y, Color.BLACK)
                original += y * bitmap.width + x
            }
        }
        val before = original.map { bitmap.getPixel(it % bitmap.width, it / bitmap.width) }

        val cleanup = AscentCsbSpeckCleanup { _, _ -> background }
        val result = cleanup.clean(
            AscentCsbSpeckCleanup.Request(
                bitmap = bitmap,
                area = Rect(0, 0, 40, 40),
                lineScale = 10,
                backgroundColor = background,
                outerRects = listOf(Rect(0, 0, 40, 40)),
                innerRects = listOf(Rect(35, 35, 39, 39)),
                scanlineRects = emptyList(),
                scanlineGeometry = geometry(40),
            ),
        )

        assertTrue(result.acceptedComponents > 12)
        assertEquals(0, result.cleanedPixels)
        assertEquals(before, original.map { bitmap.getPixel(it % bitmap.width, it / bitmap.width) })
        bitmap.recycle()
    }
}
