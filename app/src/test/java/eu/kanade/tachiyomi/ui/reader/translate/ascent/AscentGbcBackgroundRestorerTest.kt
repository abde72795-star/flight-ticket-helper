package eu.kanade.tachiyomi.ui.reader.translate.ascent

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentGbcBackgroundRestorerTest {

    @Test
    fun candidatePixelsMustBeOutsideTheSourceQrbAndEbcIntersection() {
        val pixels = intArrayOf(
            0xff640000.toInt(),
            0xff960000.toInt(),
            0xff540000.toInt(),
            0xff5a0000.toInt(),
        )
        val letteringZone = booleanArrayOf(false, true, false, false)
        val background = intArrayOf(0xff000000.toInt())

        val selected = AscentGbcBackgroundRestorer.sourceCandidateIndexes(
            pixels = pixels,
            letteringZone = letteringZone,
            backgroundColors = background,
            minimumBackgroundDistance = 84,
        )

        // Pixel 1 is far from the background but lies inside zArr2 and is excluded.
        // Pixel 2 is outside zArr2 but exactly 84 away and is excluded by the strict > check.
        // Pixels 0 and 3 are outside zArr2 and strictly beyond the background threshold.
        assertArrayEquals(intArrayOf(0, 3), selected)
    }

    @Test
    fun letterStrokeRequiresDistanceGreaterThan120AndCloserThanBackground() {
        val pixel = 0xff000000.toInt()
        val letterAt121 = intArrayOf(0xff790000.toInt())
        val backgroundAt200 = intArrayOf(0xffc80000.toInt())

        assertTrue(
            AscentGbcBackgroundRestorer.isSourceLetterStrokeCandidate(
                pixel,
                letterAt121,
                backgroundAt200,
            ),
        )
    }

    @Test
    fun letterStrokeRejectsDistanceAt120() {
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceLetterStrokeCandidate(
                0xff000000.toInt(),
                intArrayOf(0xff780000.toInt()),
                intArrayOf(0xffc80000.toInt()),
            ),
        )
    }

    @Test
    fun letterStrokeRejectsWhenBackgroundIsCloserOrTied() {
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceLetterStrokeCandidate(
                0xff000000.toInt(),
                intArrayOf(0xff790000.toInt()),
                intArrayOf(0xff790000.toInt()),
            ),
        )
    }
}
