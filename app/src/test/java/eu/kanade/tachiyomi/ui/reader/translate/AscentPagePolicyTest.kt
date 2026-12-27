package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentPagePolicyTest {

    @Test
    fun `only an oversized ordinary page is sampled down`() {
        assertEquals(1, AscentPageDecode.sampleSize(2000, 3000, 40_000_000))
        assertEquals(2, AscentPageDecode.sampleSize(6000, 8000, 40_000_000))
        assertNull(AscentPageDecode.sampleSize(2000, 30_000, 40_000_000))
    }

    @Test
    fun `a failed page waits 3, 6 and 15 seconds and is then left`() {
        var now = 0L
        val retries = AscentPageRetries<Int> { now }
        for (delay in listOf(3_000L, 6_000L, 15_000L)) {
            retries.failed(1)
            assertEquals(delay, retries.waitBeforeRetry(1))
            assertFalse(retries.take(1))
            now += delay
            assertTrue(retries.take(1))
        }
        retries.failed(1)
        assertNull(retries.waitBeforeRetry(1))
        retries.loaded(1)
        assertNull(retries.waitBeforeRetry(1))
    }
}
