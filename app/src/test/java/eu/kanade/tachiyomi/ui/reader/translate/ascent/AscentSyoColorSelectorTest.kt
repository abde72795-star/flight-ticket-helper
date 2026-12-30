package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AscentSyoColorSelectorTest {

    @Test
    fun rgbDistanceMatchesSourceAndIgnoresAlpha() {
        assertEquals(
            40,
            AscentSyoColorSelector.rgbDistance(0xff64788c.toInt(), 0x005a968c),
        )
    }

    @Test
    fun sourceColorIsIntegerRgbMeanWithOpaqueAlpha() {
        val pixels = intArrayOf(
            Color.rgb(10, 20, 30),
            Color.rgb(11, 23, 35),
            Color.rgb(12, 26, 40),
        )

        assertEquals(
            Color.rgb(11, 23, 35),
            AscentSyoColorSelector.averageCandidateColor(pixels, listOf(0, 1, 2)),
        )
        assertNull(AscentSyoColorSelector.averageCandidateColor(pixels, emptyList()))
    }

    @Test
    fun neighborIndexesMatchSourceRowMajorEightConnectivityWithoutWrapping() {
        assertEquals(
            listOf(0, 1, 3, 4),
            AscentSyoColorSelector.neighborIndexes(index = 0, width = 3, height = 3),
        )
        assertEquals(
            listOf(0, 1, 2, 3, 5, 6, 7, 8),
            AscentSyoColorSelector.neighborIndexes(index = 4, width = 3, height = 3),
        )
        assertEquals(
            listOf(1, 2, 4, 5),
            AscentSyoColorSelector.neighborIndexes(index = 8, width = 3, height = 3),
        )
    }
}
