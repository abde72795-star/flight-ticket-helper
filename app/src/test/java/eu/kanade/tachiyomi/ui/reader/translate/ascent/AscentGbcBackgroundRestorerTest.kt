package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Rect
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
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

        // Index 1 is outside zArr2 and is excluded despite its background distance.
        // Index 2 is inside zArr2 but exactly 84 away and fails the strict > check.
        // Indices 0 and 3 are inside zArr2 and strictly beyond the background threshold.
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
    fun enclosedPixelCountUsesExteriorReachabilityAndExcludesExistingStrokes() {
        val strokes = booleanArrayOf(false, false, true, false)
        val letteringZone = booleanArrayOf(true, true, true, true)
        val exterior = booleanArrayOf(true, false, true, false)

        val enclosed = AscentGbcBackgroundRestorer.sourceEnclosedLetterPixelCount(
            strokes = strokes,
            letteringZone = letteringZone,
            exterior = exterior,
        )

        assertEquals(2, enclosed)
    }

    @Test
    fun enclosedCountExcludesExteriorReachableUnfilledPixels() {
        val strokes = booleanArrayOf(false, false, true, false, false)
        val letteringZone = booleanArrayOf(true, true, true, true, false)
        val exterior = booleanArrayOf(true, false, true, false, false)

        assertEquals(
            2,
            AscentGbcBackgroundRestorer.sourceEnclosedLetterPixelCount(
                strokes = strokes,
                letteringZone = letteringZone,
                exterior = exterior,
            ),
        )
    }

    @Test
    fun pushPullPyramidContinuesUntilBothDimensionsReachOne() {
        assertTrue(AscentGbcBackgroundRestorer.sourcePushPullNeedsAnotherLevel(1, 5))
        assertTrue(AscentGbcBackgroundRestorer.sourcePushPullNeedsAnotherLevel(5, 1))
        assertTrue(AscentGbcBackgroundRestorer.sourcePushPullNeedsAnotherLevel(2, 2))
        assertFalse(AscentGbcBackgroundRestorer.sourcePushPullNeedsAnotherLevel(1, 1))
    }

    @Test
    fun restorationMaskRequiresBothQrbAndOuterDilationBeforeColorClassification() {
        assertTrue(
            AscentGbcBackgroundRestorer.isSourceBackgroundRepairPixel(
                inRegion = true,
                inOuterDilation = true,
                letterDistance = 121,
                backgroundDistance = 200,
            ),
        )
        assertTrue(
            AscentGbcBackgroundRestorer.isSourceBackgroundRepairPixel(
                inRegion = true,
                inOuterDilation = true,
                letterDistance = 120,
                backgroundDistance = 120,
            ),
        )
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceBackgroundRepairPixel(
                inRegion = false,
                inOuterDilation = true,
                letterDistance = 200,
                backgroundDistance = 10,
            ),
        )
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceBackgroundRepairPixel(
                inRegion = true,
                inOuterDilation = false,
                letterDistance = 200,
                backgroundDistance = 10,
            ),
        )
        assertFalse(
            AscentGbcBackgroundRestorer.isSourceBackgroundRepairPixel(
                inRegion = true,
                inOuterDilation = true,
                letterDistance = 120,
                backgroundDistance = 121,
            ),
        )
    }

    @Test
    fun enclosedInteriorFillChangesOnlyNonExteriorPixelsInsideTheLetteringZone() {
        val strokes = booleanArrayOf(false, false, true, false)
        val letteringZone = booleanArrayOf(true, true, true, true)
        val exterior = booleanArrayOf(true, false, true, false)

        AscentGbcBackgroundRestorer.applySourceEnclosedInteriorFill(
            strokes = strokes,
            letteringZone = letteringZone,
            exterior = exterior,
            maximumEnclosedShare = 0.5f,
        )

        assertArrayEquals(booleanArrayOf(false, true, true, true), strokes)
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

    @Test
    fun borderPaletteSamplesUseEbcRatherThanQrb() {
        val bitmap = sampledBitmap(width = 10, height = 10)
        val samples = AscentGbcBackgroundRestorer.collectBorderSamples(
            bitmap = bitmap,
            bounds = Rect(3, 3, 7, 7),
            ebc = AscentGbcRegionFilter { x, _ -> x % 2 == 0 },
        )

        assertTrue(samples.isNotEmpty())
        assertTrue(samples.all { (it % 20) % 2 == 0 })
    }

    @Test
    fun sparseSrbPassFallsBackToEbcOnlyAndDoesNotReverseTheSourceOrder() {
        val bitmap = sampledBitmap(width = 20, height = 20)
        val samples = AscentGbcBackgroundRestorer.collectFallbackGridSamples(
            bitmap = bitmap,
            bounds = Rect(1, 1, 5, 5),
            ebc = AscentGbcRegionFilter { x, _ -> x >= 2 },
            secondaryFilter = AscentGbcRegionFilter { x, _ -> x == 1 },
        )

        // EBC∩SRB has no matches, so the source clears that sparse pass and retries EBC alone:
        // 3 columns × 4 rows = 12 samples. The old reversed pass would return zero here.
        assertEquals(12, samples.size)
        assertTrue(samples.all { (it % 20) >= 2 })
    }

    @Test
    fun fallbackGridRejectsTheSecondPassWhenItStillHasFewerThanTwelveSamples() {
        val bitmap = sampledBitmap(width = 20, height = 20)
        val samples = AscentGbcBackgroundRestorer.collectFallbackGridSamples(
            bitmap = bitmap,
            bounds = Rect(1, 1, 3, 3),
            ebc = AscentGbcRegionFilter { _, _ -> true },
            secondaryFilter = null,
        )

        // The source clears an undersized EBC-only pass before clustering the border palette.
        assertTrue(samples.isEmpty())
    }

    @Test
    fun sourceSmoothingUpdatesOnlyInnerDilationPixelsWithoutAddingColorBias() {
        val red = floatArrayOf(10f, 0f, 30f)
        val green = floatArrayOf(20f, 0f, 40f)
        val blue = floatArrayOf(30f, 0f, 50f)
        val innerDilation = booleanArrayOf(false, true, false)
        val allowedNeighbours = booleanArrayOf(true, false, true)

        AscentGbcBackgroundRestorer.smoothReconstruction(
            red = red,
            green = green,
            blue = blue,
            smoothMask = innerDilation,
            neighborMask = allowedNeighbours,
            width = 3,
            height = 1,
        )

        assertEquals(10f, red[0])
        assertEquals(20f, green[0])
        assertEquals(30f, blue[0])
        assertEquals(20f, red[1])
        assertEquals(30f, green[1])
        assertEquals(40f, blue[1])
        assertEquals(30f, red[2])
        assertEquals(40f, green[2])
        assertEquals(50f, blue[2])
    }

    private fun sampledBitmap(width: Int, height: Int): Bitmap {
        val bitmap = mockk<Bitmap>()
        every { bitmap.width } returns width
        every { bitmap.height } returns height
        every { bitmap.getPixel(any(), any()) } answers {
            val x = firstArg<Int>()
            val y = secondArg<Int>()
            y * width + x
        }
        return bitmap
    }

}
