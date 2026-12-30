package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
import android.graphics.Rect
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
class AscentGbcFiltersTest {

    private fun geometry(): AscentCsbScanlineGeometry = AscentCsbScanlineGeometry(
        bounds = Rect(0, 0, 10, 10),
        pageOffset = 0,
        topByX = IntArray(10) { 0 },
        bottomByX = IntArray(10) { 9 },
        minXByRow = (0..9).associateWith { 0 },
        maxXByRow = (0..9).associateWith { 9 },
        rowXSegments = emptyMap(),
    )

    @Test
    fun wrbRequiresPointInsideOuterAndOutsideItsPairedInnerRect() {
        val filter = AscentWrbFilter(
            outerRects = listOf(Rect(0, 0, 10, 10), Rect(20, 20, 30, 30)),
            innerRects = listOf(Rect(2, 2, 8, 8), Rect(22, 22, 28, 28)),
        )

        assertTrue(filter.allows(1, 1))
        assertFalse(filter.allows(4, 4))
        assertTrue(filter.allows(21, 21))
        assertFalse(filter.allows(15, 15))
    }

    @Test
    fun xrbRequiresCsbColumnEnvelopeAndAnyAdditionalRectWhenPresent() {
        val scanlineGeometry = geometry()
        val unrestricted = AscentXrbFilter(scanlineGeometry, emptyList())
        val restricted = AscentXrbFilter(
            scanlineGeometry,
            listOf(Rect(4, 4, 7, 7)),
        )

        assertTrue(unrestricted.allows(5, 5))
        assertFalse(unrestricted.allows(0, 5))
        assertTrue(restricted.allows(5, 5))
        assertFalse(restricted.allows(8, 5))
        assertFalse(restricted.allows(5, 10))
    }

    @Test
    fun urbAndVrbUseTheOriginalHalfOpenRectContainment() {
        val urb = AscentUrbFilter(
            paddedRects = listOf(Rect(1, 1, 5, 5), Rect(8, 8, 10, 10)),
            optionalRect = Rect(12, 12, 14, 14),
        )
        val vrb = AscentVrbFilter(Rect(1, 1, 5, 5))

        assertTrue(urb.allows(1, 1))
        assertTrue(urb.allows(13, 13))
        assertFalse(urb.allows(5, 4))
        assertTrue(vrb.allows(4, 4))
        assertFalse(vrb.allows(5, 4))
    }
}
