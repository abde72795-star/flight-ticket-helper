package eu.kanade.tachiyomi.ui.reader.translate.ascent

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentGbcBackgroundRestorerTest {

    @Test
    fun candidatePixelsMustBelongToTheSourceLetteringZone() {
        val pixels = intArrayOf(
            0xff640000.toInt(),
            0xff960000.toInt(),
            0xff540000.toInt(),
            0xff5a0000.toInt(),
        )
        val letteringZone = booleanArrayOf(true, false, true, true)
        val background = intArrayOf(0xff000000.toInt())

        val selected = AscentGbcBackgroundRestorer.sourceCandidateIndexes(
            pixels = pixels,
            letteringZone = letteringZone,
            backgroundColors = background,
            minimumBackgroundDistance = 84,
        )

        // Pixel 1 is far from the background but outside the source ebc mask.
        // Pixel 2 is exactly 84 away and is excluded by the source's strict > check.
        // Pixels 0 and 3 are inside the mask and strictly beyond the threshold.
        assertArrayEquals(intArrayOf(0, 3), selected)
    }

    @Test
    fun letterStrokeAcceptsDistanceAt120AndRequiresBeingCloserThanBackground() {
        val pixel = 0xff000000.toInt()
        val letterAt120 = intArrayOf(0xff780000.toInt())
        val backgroundAt200 = intArrayOf(0xffc80000.toInt())

        assertTrue(
            AscentGbcBackgroundRestorer.isSourceLetterStrokeCandidate(
                pixel,
                letterAt120,
                backgroundAt200,
            ),
        )
    }

    @Test
    fun letterStrokeRejectsDistanceAbove120() {
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceLetterStrokeCandidate(
                0xff000000.toInt(),
                intArrayOf(0xff790000.toInt()),
                intArrayOf(0xffc80000.toInt()),
            ),
        )
    }

    @Test
    fun letterStrokeRejectsTieWithBackgroundDistance() {
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceLetterStrokeCandidate(
                0xff000000.toInt(),
                intArrayOf(0xff3c0000.toInt()),
                intArrayOf(0xff3c0000.toInt()),
            ),
        )
    }
}
