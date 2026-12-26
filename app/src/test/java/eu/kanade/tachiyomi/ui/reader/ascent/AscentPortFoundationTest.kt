package eu.kanade.tachiyomi.ui.reader.ascent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AscentPortFoundationTest {

    @Test
    fun modelRegistryContainsAllAscentScriptPacks() {
        assertEquals(11, AscentModelRegistry.byScript.size)
        assertEquals(
            AscentModelRegistry.pack(AscentOcrScript.HAN),
            AscentModelRegistry.pack(AscentOcrScript.JAPANESE),
        )
        assertEquals(
            "arabic.onnx",
            AscentModelRegistry.pack(AscentOcrScript.ARABIC).recognition.fileName,
        )
    }

    @Test
    fun allModelFilesHaveAscentChecksumsAndPinnedUrls() {
        assertTrue(AscentModelRegistry.allFiles.isNotEmpty())
        AscentModelRegistry.allFiles.forEach { file ->
            assertEquals(64, file.sha256.length)
            assertTrue(file.expectedBytes > 0)
            assertTrue("/resolve/" in file.downloadUrl)
        }
    }

    @Test
    fun aheadAndCacheFormulasMatchAscent() {
        assertEquals(8, AscentPageTranslationPolicy.aheadPages(0))
        assertEquals(10, AscentPageTranslationPolicy.aheadPages(1))
        assertEquals(12, AscentPageTranslationPolicy.aheadPages(2))

        assertEquals(4, AscentPageTranslationPolicy.nextChapterPages(0))
        assertEquals(5, AscentPageTranslationPolicy.nextChapterPages(1))
        assertEquals(6, AscentPageTranslationPolicy.nextChapterPages(2))

        assertEquals(
            AscentPageTranslationPolicy.CacheBudget(16 * 1024 * 1024, 12 * 1024 * 1024),
            AscentPageTranslationPolicy.cacheBudget(0),
        )
        assertEquals(
            AscentPageTranslationPolicy.CacheBudget(64 * 1024 * 1024, 48 * 1024 * 1024),
            AscentPageTranslationPolicy.cacheBudget(2),
        )
    }

    @Test
    fun stripWindowMatchesAscentFourPageCoreAndAdjacentContext() {
        val window = AscentPageTranslationPolicy.stripWindow(
            pageIndex = 5,
            pageCount = 20,
        )

        assertNotNull(window)
        assertEquals(4, window!!.coreStart)
        assertEquals(8, window.coreEndExclusive)
        assertEquals(3, window.contextStart)
        assertEquals(9, window.contextEndExclusive)
        assertEquals(9, window.followingStart)
        assertEquals(17, window.followingEndExclusive)
    }

    @Test
    fun stripArgumentsMatchAscentIndexArithmetic() {
        val args = AscentPageTranslationPolicy.stripArguments(
            pageIndex = 5,
            pageCount = 20,
            firstContiguousIndex = 1,
            afterContiguousIndex = 6,
        )

        assertNotNull(args)
        assertEquals(1, args!!.want)
        assertEquals(0, args.coreFrom)
        assertEquals(4, args.coreTo)
        assertTrue(args.moreAbove)
        assertTrue(args.moreBelow)
    }

    @Test
    fun stripWindowRejectsInvalidPagesAndPageIndex() {
        assertNull(AscentPageTranslationPolicy.stripWindow(0, 0))
        assertNull(AscentPageTranslationPolicy.stripWindow(-1, 10))
        assertNull(AscentPageTranslationPolicy.stripWindow(10, 10))
    }

    @Test
    fun tallPageThresholdMatchesAscentStrictGreaterThanFour() {
        assertFalse(AscentPageTranslationPolicy.isManyScreensTall(100, 400))
        assertTrue(AscentPageTranslationPolicy.isManyScreensTall(100, 401))
    }

    @Test
    fun pageKeyIncludesAllFourAscentComponents() {
        assertEquals(
            "ar|chapter-42|7|12000",
            AscentPageTranslationPolicy.pageKey(
                languageKey = "ar",
                chapterId = 42L,
                pageIndex = 7,
                imageByteCount = 12000,
                delimiter = "|",
            ),
        )
    }
}
