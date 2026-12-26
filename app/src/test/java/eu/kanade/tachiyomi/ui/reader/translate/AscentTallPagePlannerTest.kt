package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AscentTallPagePlannerTest {

    @Test
    fun pageAtFourToOneAspectRatioIsNotSplit() {
        assertEquals(1, AscentTallPagePlanner.sliceCount(width = 1000, height = 4000))
    }

    @Test
    fun pageAboveFourToOneUsesAscentSliceCountAndEvenBoundaries() {
        val slices = AscentTallPagePlanner.plan(width = 800, height = 5000)

        assertEquals(3, slices.size)
        assertEquals(0, slices.first().top)
        assertEquals(5000, slices.last().bottom)

        slices.zipWithNext().forEach { (left, right) ->
            assertEquals(left.bottom, right.top)
        }

        slices.dropLast(1).forEach { slice ->
            assertEquals(0, slice.bottom and 1)
        }
    }

    @Test
    fun sliceCountUsesTheTwentyFiveWidthHeightTarget() {
        // ceil(5000 / (800 * 2.5)) = 3
        assertEquals(3, AscentTallPagePlanner.sliceCount(width = 800, height = 5000))
    }

    @Test
    fun invalidDimensionsProduceNoSlices() {
        assertTrue(AscentTallPagePlanner.plan(0, 1000).isEmpty())
        assertTrue(AscentTallPagePlanner.plan(1000, 0).isEmpty())
    }
}
