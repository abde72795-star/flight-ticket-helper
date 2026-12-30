package eu.kanade.tachiyomi.ui.reader.translate.ascent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import java.util.concurrent.atomic.AtomicInteger

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class AscentPageTranslationEngineTest {

    private data class Page(
        val id: String,
        val chapter: Long = 1L,
        val index: Int = 0,
        val image: ByteArray = byteArrayOf(1, 2, 3),
    )

    private class ReaderPort(
        val pages: List<Page>,
    ) : AscentReaderPagePort<Page> {
        val translated = mutableListOf<Pair<String, ByteArray>>()

        override fun pagesOf(page: Page): List<Page> = listOf(page)
        override fun pageId(page: Page): String = page.id
        override fun chapterId(page: Page): Long = page.chapter
        override fun pageIndex(page: Page): Int = page.index
        override fun isReady(page: Page): Boolean = true
        override fun hasStream(page: Page): Boolean = true
        override fun readPage(page: Page): ByteArray = page.image
        override fun pageKey(page: Page, image: ByteArray, source: String, target: String): String =
            "$source>$target:${page.chapter}:${page.index}:${image.size}"
        override fun isManyScreensTall(image: ByteArray): Boolean = false
        override fun isActive(page: Page): Boolean = true
        override fun distance(page: Page, onScreen: (() -> FloatArray?)?, part: Float?): Int = 0
        override fun nearerMayAsk(page: Page, onScreen: (() -> FloatArray?)?): Boolean = false
        override fun nextChapterPages(page: Page, count: Int): List<Page> = emptyList()
        override suspend fun loadAhead(page: Page) = Unit
        override suspend fun awaitReady(page: Page) = Unit
        override fun onPagesStale(pageIds: Set<String>?) = Unit
        override fun isPageCachedQuietly(page: Page): Boolean = false
        override fun nextChapterMayArrive(page: Page): Boolean = false
        override fun onPageTranslated(page: Page, translatedImage: ByteArray, ahead: Boolean) {
            translated += page.id to translatedImage
        }
    }

    private class DirectTranslator(
        private val action: suspend (ByteArray, String, String) -> ByteArray?,
    ) : AscentPageTranslator {
        override suspend fun translate(
            image: ByteArray,
            key: String,
            sourceLanguage: String,
        ): ByteArray? = action(image, key, sourceLanguage)

        override suspend fun translateStrip(
            keys: List<String>,
            images: List<ByteArray>,
            want: Int,
            coreFrom: Int,
            coreTo: Int,
            sourceLanguage: String,
            targetLanguage: String,
            moreAbove: Boolean,
            moreBelow: Boolean,
            progress: AscentPageTranslator.Progress,
            nextKeys: List<String>,
            nextImages: List<ByteArray>,
        ): Map<String, ByteArray>? = error("A one-page test must use the direct translation path")
    }

    private fun engine(
        reader: ReaderPort,
        translator: AscentPageTranslator,
    ) = AscentPageTranslationEngine(
        reader = reader,
        translator = translator,
        aheadTier = { 0 },
        phoneTier = { 0 },
        viewerShowsFiles = { false },
    ).apply {
        setLanguages("en", "ar")
    }

    @Test
    fun directTranslationsShareTheSamePipelineLock() = runTest {
        val active = AtomicInteger(0)
        val maximumActive = AtomicInteger(0)
        val reader = ReaderPort(
            listOf(Page("p0"), Page("p1", index = 1)),
        )
        val translator = DirectTranslator { image, _, _ ->
            val count = active.incrementAndGet()
            maximumActive.updateAndGet { maxOf(it, count) }
            try {
                delay(20)
                image + byteArrayOf(9)
            } finally {
                active.decrementAndGet()
            }
        }
        val engine = engine(reader, translator)

        try {
            val first = async { engine.translateCurrent(reader.pages[0]) }
            val second = async { engine.translateCurrent(reader.pages[1]) }
            assertTrue(first.await()?.isNotEmpty() == true)
            assertTrue(second.await()?.isNotEmpty() == true)
            assertEquals(1, maximumActive.get())
            assertEquals(2, reader.translated.size)
        } finally {
            engine.close()
        }
    }

    @Test
    fun directTranslationDoesNotPublishAfterTheActiveLanguageChanges() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reader = ReaderPort(listOf(Page("p0")))
        val translator = DirectTranslator { image, _, _ ->
            started.complete(Unit)
            release.await()
            image + byteArrayOf(7)
        }
        val engine = engine(reader, translator)

        try {
            val request = async { engine.translateCurrent(reader.pages.single()) }
            started.await()
            engine.setLanguages("fr", "ar")
            release.complete(Unit)

            assertNull(request.await())
            assertTrue(reader.translated.isEmpty())
        } finally {
            engine.close()
        }
    }

    @Test
    fun emptyDirectTranslationUsesTheOriginalImageSentinel() = runTest {
        val page = Page("blank")
        val reader = ReaderPort(listOf(page))
        val engine = engine(reader, DirectTranslator { _, _, _ -> byteArrayOf() })

        try {
            val result = engine.translateCurrent(page)
            assertTrue(result!!.contentEquals(page.image))
            assertTrue(reader.translated.single().second.contentEquals(page.image))
        } finally {
            engine.close()
        }
    }
}
