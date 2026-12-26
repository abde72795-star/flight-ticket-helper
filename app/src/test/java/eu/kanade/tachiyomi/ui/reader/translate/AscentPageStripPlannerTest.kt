package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AscentPageStripPlannerTest {

    @Test
    fun `core is aligned to groups of four with one page of context`() {
        val plan = AscentPageStripPlanner.plan(
            requestedPage = 5,
            pageCount = 20,
            manyScreensTall = false,
            isReadable = { true },
        )

        assertNotNull(plan)
        plan!!
        assertEquals(4, plan.alignedCoreStart)
        assertEquals(8, plan.alignedCoreEndExclusive)
        assertEquals(3, plan.contextStart)
        assertEquals(9, plan.contextEndExclusive)
        assertEquals(2, plan.currentLocalIndex)
        assertEquals(1, plan.coreStartLocalIndex)
        assertEquals(5, plan.coreEndLocalIndex)
    }

    @Test
    fun `following context is capped at eight contiguous pages`() {
        val plan = AscentPageStripPlanner.plan(
            requestedPage = 5,
            pageCount = 30,
            manyScreensTall = false,
            isReadable = { it in 0..20 },
        )!!

        assertEquals((9..16).toList(), plan.followingPageIndexes)
        assertTrue(plan.hasMoreBelow)
    }

    @Test
    fun `a gap on the right disables following context`() {
        val plan = AscentPageStripPlanner.plan(
            requestedPage = 5,
            pageCount = 30,
            manyScreensTall = false,
            isReadable = { it != 8 },
        )!!

        assertTrue(plan.contextEndExclusive <= 8)
        assertTrue(plan.followingPageIndexes.isEmpty())
        assertTrue(plan.hasMoreBelow)
    }

    @Test
    fun `a single contiguous page is not a strip unless page is many screens tall`() {
        val unreadable = setOf(4, 6, 7, 8)
        val normal = AscentPageStripPlanner.plan(
            requestedPage = 5,
            pageCount = 20,
            manyScreensTall = false,
            isReadable = { it !in unreadable },
        )
        assertNull(normal)

        val tall = AscentPageStripPlanner.plan(
            requestedPage = 5,
            pageCount = 20,
            manyScreensTall = true,
            isReadable = { it !in unreadable },
        )
        assertNotNull(tall)
        tall!!
        assertEquals(1, tall.contextEndExclusive - tall.contextStart)
    }

    @Test
    fun `first and last chapter strips stay inside page bounds`() {
        val first = AscentPageStripPlanner.plan(0, 5, false) { true }!!
        assertEquals(0, first.contextStart)
        assertEquals(5, first.contextEndExclusive)
        assertFalse(first.hasMoreAbove)
        assertFalse(first.hasMoreBelow)

        val last = AscentPageStripPlanner.plan(4, 5, false) { true }!!
        assertEquals(3, last.contextStart)
        assertEquals(5, last.contextEndExclusive)
        assertFalse(last.hasMoreAbove)
        assertFalse(last.hasMoreBelow)
    }
}
