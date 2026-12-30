package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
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
    fun neighborIterationMatchesSourceRowMajorEightConnectivityWithoutWrapping() {
        fun neighbors(index: Int): List<Int> = buildList {
            AscentSyoColorSelector.forEachNeighbor(index, width = 3, height = 3, action = ::add)
        }

        assertEquals(listOf(1, 3, 4), neighbors(index = 0))
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8), neighbors(index = 4))
        assertEquals(listOf(4, 5, 7), neighbors(index = 8))
    }
}
