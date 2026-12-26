package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AscentPageAheadPolicyTest {

    @Test
    fun tierControlsTheAheadAndNextChapterWindows() {
        assertEquals(8, AscentPageAheadPolicy.aheadPages(0))
        assertEquals(10, AscentPageAheadPolicy.aheadPages(1))
        assertEquals(12, AscentPageAheadPolicy.aheadPages(2))

        assertEquals(4, AscentPageAheadPolicy.nextChapterPages(0))
        assertEquals(5, AscentPageAheadPolicy.nextChapterPages(1))
        assertEquals(6, AscentPageAheadPolicy.nextChapterPages(2))
    }

    @Test
    fun currentChapterWindowContainsOnlyTheNextEightPagesAtTierZero() {
        assertEquals(
            4..11,
            AscentPageAheadPolicy.currentChapterIndexes(
                currentIndex = 3,
                pageCount = 30,
                aheadTier = 0,
            ),
        )
    }

    @Test
    fun nextChapterIsPreparedOnlyWhenTheAheadWindowReachesTheEnd() {
        assertFalse(
            AscentPageAheadPolicy.shouldPrepareNextChapter(
                currentIndex = 10,
                pageCount = 20,
                aheadTier = 0,
            ),
        )
        assertTrue(
            AscentPageAheadPolicy.shouldPrepareNextChapter(
                currentIndex = 11,
                pageCount = 20,
                aheadTier = 0,
            ),
        )
    }

    @Test
    fun nextChapterWindowIsBoundedByTheActualChapterLength() {
        assertEquals(
            0..2,
            AscentPageAheadPolicy.nextChapterIndexes(
                nextPageCount = 3,
                aheadTier = 0,
            ),
        )
        assertTrue(AscentPageAheadPolicy.nextChapterIndexes(0, 0).isEmpty())
    }
}
