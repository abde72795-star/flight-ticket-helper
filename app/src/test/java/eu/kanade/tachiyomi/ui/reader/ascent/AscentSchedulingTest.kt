package eu.kanade.tachiyomi.ui.reader.ascent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AscentSchedulingTest {

    @Test
    fun aheadFetchHelpersMatchAscentRules() {
        assertEquals(6, AscentAheadFetches.below(5, 10, true))
        assertNull(AscentAheadFetches.below(9, 10, true))
        assertNull(AscentAheadFetches.below(5, 10, false))

        assertEquals("page-key", AscentAheadFetches.pageOf("page-key#strip-2"))

        assertEquals(
            2,
            AscentAheadFetches.readyRun(5) { it < 2 },
        )

        assertEquals(
            listOf(1, 3),
            AscentAheadFetches.toAsk(
                keys = listOf("p0", "p1", "p2", "p3"),
                firstIndex = 0,
                isReady = { it == 0 || it == 2 },
                alreadyFetched = { it == "p2" },
            ),
        )

        assertEquals(
            listOf("p2#strip", "p3"),
            AscentAheadFetches.toLetGo(
                fetchedKeys = listOf("p1#strip", "p2#strip", "p3"),
                keptPageKeys = setOf("p1"),
            ),
        )
    }

    @Test
    fun languageFolderAndKeyMatchAscent() {
        val ordinary = AscentLanguages(
            source = "ja",
            target = "ar",
            detected = false,
        )
        assertEquals("ja_to_ar", ordinary.folder)
        assertEquals("ja>ar", ordinary.key)

        val detected = AscentLanguages(
            source = "auto",
            target = "en",
            detected = true,
            lettering = "manga",
        )
        assertEquals("en", detected.folder)
        assertEquals("auto>en|manga", detected.key)
    }

    @Test
    fun turnsOnlyAllowsLowestPriorityWaiterToEnter() {
        val turns = AscentTurns()

        assertTrue(
            turns.enter(
                priority = { 0 },
                continueWaiting = { true },
                waitBeforeTaking = { false },
            ),
        )

        val waiterStarted = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()

        try {
            val waiter = executor.submit<Boolean> {
                turns.enter(
                    priority = { -1 },
                    continueWaiting = {
                        waiterStarted.countDown()
                        true
                    },
                    waitBeforeTaking = { false },
                )
            }

            assertTrue(waiterStarted.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(turns.nearerWaits(0))

            turns.leave()

            assertTrue(waiter.get(2, java.util.concurrent.TimeUnit.SECONDS))
            turns.leave()
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun retryAllowanceUsesAscentLinearBackoffAndBudget() {
        val retries = AscentRetryAllowance(
            max = 2,
            firstDelayMs = 5_000,
            maxDelayMs = 30_000,
            waitMs = 20_000,
        )

        assertEquals(5_000L, retries.failed("p1", 100_000))
        assertTrue(retries.isPending())
        assertTrue(retries.isUnsettled("p1"))

        assertNull(retries.failed("p2", 100_000))
        assertEquals(
            setOf("p1", "p2"),
            retries.due(105_000),
        )
        assertFalse(retries.isPending())

        assertTrue(retries.settled("p1"))
        assertFalse(retries.isUnsettled("p1"))
    }
}
