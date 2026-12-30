package eu.kanade.tachiyomi.ui.reader.translate.ascent

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentGbcBackgroundRestorerTest {

    @Test
    fun candidatePixelsMustBeOutsideTheSourceSecondaryMask() {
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

        // zArr2 is true only for !qrb && ebc, so candidate index 1 is excluded.
        // Index 2 is outside zArr2 but exactly 84 away and fails the strict > check.
        // Indices 0 and 3 are outside zArr2 and strictly beyond the background threshold.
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
