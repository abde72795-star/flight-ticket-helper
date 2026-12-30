package eu.kanade.tachiyomi.ui.reader.translate.ascent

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
            0xff0a141e.toInt(),
            0xff0b1723.toInt(),
            0xff0c1a28.toInt(),
        )

        assertEquals(
            0xff0b1723.toInt(),
            AscentSyoColorSelector.averageCandidateColor(pixels, listOf(0, 1, 2)),
        )
        assertNull(AscentSyoColorSelector.averageCandidateColor(pixels, emptyList()))
    }

    @Test
    fun neighborIterationMatchesSourceRowMajorEightConnectivityWithoutWrapping() {
        fun neighbors(index: Int): List<Int> = buildList {
            AscentSyoColorSelector.forEachNeighbor(index, width = 3, height = 3, action = ::add)
        }

        assertEquals(listOf(1, 3, 4), neighbors(index = 0))
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8), neighbors(index = 4))
        assertEquals(listOf(4, 5, 7), neighbors(index = 8))
    }
}
