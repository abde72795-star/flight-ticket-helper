package eu.kanade.tachiyomi.ui.reader.translate.ascent

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentGbcBackgroundRestorerTest {

    @Test
    fun candidatePixelsMustBeInsideTheSourceQrbAndEbcIntersection() {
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

        // Pixel 1 is far from the background but outside zArr2 and is excluded.
        // Pixel 2 is inside zArr2 but exactly 84 away and is excluded by the strict > check.
        // Pixels 0 and 3 are inside zArr2 and strictly beyond the background threshold.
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
    fun enclosedPixelsAreCountedInsideTheLetteringZoneAndOutsideExterior() {
        val strokes = booleanArrayOf(false, false, false, true)
        val letteringZone = booleanArrayOf(true, true, false, true)
        val exterior = booleanArrayOf(false, true, false, false)

        val enclosed = AscentGbcBackgroundRestorer.sourceEnclosedLetterPixelCount(
            strokes = strokes,
            letteringZone = letteringZone,
            exterior = exterior,
        )

        org.junit.jupiter.api.Assertions.assertEquals(1, enclosed)
    }

    @Test
    fun enclosedInteriorFillChangesOnlyNonExteriorPixelsInsideTheLetteringZone() {
        val strokes = booleanArrayOf(false, false, false, true)
        val letteringZone = booleanArrayOf(true, true, false, true)
        val exterior = booleanArrayOf(false, true, false, false)

        AscentGbcBackgroundRestorer.applySourceEnclosedInteriorFill(
            strokes = strokes,
            letteringZone = letteringZone,
            exterior = exterior,
            maximumEnclosedShare = 0.5f,
        )

        assertArrayEquals(booleanArrayOf(true, false, false, true), strokes)
    }

    @Test
    fun antialiasExpansionRequiresFirstDilationAndDistanceAbove36() {
        assertTrue(
            AscentGbcBackgroundRestorer.shouldAddSourceAntialiasStroke(
                inFirstDilation = true,
                alreadyStroke = false,
                backgroundDistance = 37,
            ),
        )
        assertFalse(
            AscentGbcBackgroundRestorer.shouldAddSourceAntialiasStroke(
                inFirstDilation = false,
                alreadyStroke = false,
                backgroundDistance = 200,
            ),
        )
        assertFalse(
            AscentGbcBackgroundRestorer.shouldAddSourceAntialiasStroke(
                inFirstDilation = true,
                alreadyStroke = true,
                backgroundDistance = 200,
            ),
        )
        assertFalse(
            AscentGbcBackgroundRestorer.shouldAddSourceAntialiasStroke(
                inFirstDilation = true,
                alreadyStroke = false,
                backgroundDistance = 36,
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
