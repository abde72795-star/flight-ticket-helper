package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentGbcBackgroundHistogramTest {

    @Test
    fun rgbDistanceIgnoresAlphaAndUsesAllThreeChannels() {
        assertEquals(
            40,
            AscentGbcBackgroundHistogram.rgbDistance(
                0xff64788c.toInt(),
                0x005a968c,
            ),
        )
    }

    @Test
    fun weightedGrayUsesSourceIntegerLumaCoefficients() {
        assertEquals(76, AscentGbcBackgroundHistogram.weightedGray(Color.RED))
        assertEquals(149, AscentGbcBackgroundHistogram.weightedGray(Color.GREEN))
        assertEquals(29, AscentGbcBackgroundHistogram.weightedGray(Color.BLUE))
    }

    @Test
    fun twoTonePageReturnsMinorityLetterColorBeforeBackgroundColor() {
        val width = 10
        val pixels = IntArray(width * 10) { Color.WHITE }
        for (y in 4..5) {
            for (x in 2..6) {
                pixels[y * width + x] = Color.BLACK
            }
        }

        val pair = AscentGbcBackgroundHistogram.splitBackgroundClasses(
            pixels = pixels,
            width = width,
            selected = BooleanArray(pixels.size) { true },
        )

        assertNotNull(pair)
        assertEquals(Color.BLACK and 0x00ffffff, pair!!.first)
        assertEquals(Color.WHITE and 0x00ffffff, pair.second)
    }

    @Test
    fun equalConnectedClassesAreRejectedWhenNeitherClassIsDominantOrMinority() {
        val width = 10
        val height = 10
        val pixels = IntArray(width * height) { index ->
            if (index % width < width / 2) Color.BLACK else Color.WHITE
        }

        assertNull(
            AscentGbcBackgroundHistogram.splitBackgroundClasses(
                pixels = pixels,
                width = width,
                selected = BooleanArray(pixels.size) { true },
            ),
        )
    }

    @Test
    fun histogramRequiresAtLeastTwentyFourSelectedSamples() {
        val pixels = IntArray(25) { if (it < 12) Color.BLACK else Color.WHITE }
        val selected = BooleanArray(pixels.size).apply {
            for (index in 0 until 23) this[index] = true
        }

        assertNull(
            AscentGbcBackgroundHistogram.splitBackgroundClasses(
                pixels = pixels,
                width = 5,
                selected = selected,
            ),
        )
    }

    @Test
    fun histogramRejectsInconsistentDimensions() {
        val pixels = IntArray(12) { if (it < 6) Color.BLACK else Color.WHITE }

        assertNull(
            AscentGbcBackgroundHistogram.splitBackgroundClasses(
                pixels = pixels,
                width = 5,
                selected = BooleanArray(pixels.size) { true },
            ),
        )
        assertNull(
            AscentGbcBackgroundHistogram.splitBackgroundClasses(
                pixels = pixels,
                width = 3,
                selected = BooleanArray(pixels.size - 1) { true },
            ),
        )
    }

    @Test
    fun firstColorMembershipUsesInclusiveDistanceAndStrictlyCloserComparison() {
        val pair = AscentGbcBackgroundHistogram.ColorPair(
            first = Color.BLACK,
            second = Color.WHITE,
        )

        assertTrue(AscentGbcBackgroundHistogram.belongsToFirst(pair, Color.rgb(50, 0, 0), 50))
        assertFalse(AscentGbcBackgroundHistogram.belongsToFirst(pair, Color.rgb(255, 255, 255), 765))
    }
}
