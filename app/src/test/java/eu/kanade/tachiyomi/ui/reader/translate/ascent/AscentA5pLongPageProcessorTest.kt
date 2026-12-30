package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.BitmapFactory
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentA5pLongPageProcessorTest {

    private class FakeBatcher : AscentA5pLongPageBatcher {
        val requests = mutableListOf<AscentA5pLongPageBatcher.Request>()

        override suspend fun translate(
            request: AscentA5pLongPageBatcher.Request,
        ): Map<String, Bitmap?> {
            requests += request
            return request.slices.mapIndexed { index, slice ->
                slice.geometry.key to Bitmap.createBitmap(
                    request.images[index].width,
                    request.images[index].height,
                    Bitmap.Config.ARGB_8888,
                ).apply {
                    eraseColor(Color.rgb(180, 40 + slice.geometry.index, 90))
                }
            }.toMap()
        }
    }

    private class StopAfterFirstRange : AscentPageTranslator.Progress {
        val partials = mutableListOf<Pair<String, ByteArray>>()
        var wantedCalls = 0

        override fun readingAt(): Float = 0f

        override fun wanted(part: Float): Boolean {
            wantedCalls++
            return wantedCalls == 1
        }

        override fun soFar(key: String, image: ByteArray) {
            partials += key to image
        }
    }

    @Test
    fun tallPageUsesSourceRangePriorityAndCompletesAllSlices() = runTest {
        val bytes = page(width = 20, height = 101)
        val processor = AscentPageProcessor(bytes, "long-page")
        val batcher = FakeBatcher()
        val engine = AscentA5pLongPageProcessor(batcher)

        try {
            val result = engine.process(
                currentPageIndex = 0,
                pageKeys = listOf("chapter:0"),
                encodedPages = listOf(bytes),
                currentProcessor = processor,
                sourceLanguage = "ja",
                targetLanguage = "ar",
                progress = null,
                showUntranslatedPictures = false,
            )

            requireNotNull(result).let {
                it.pageKey shouldBe "chapter:0"
                it.complete shouldBe true
                it.completedSliceCount shouldBe 3
                it.totalSliceCount shouldBe 3
                it.pageBytes.isNotEmpty() shouldBe true
                it.neighborPages shouldBe emptyMap()
            }
            batcher.requests.map { it.selectedRange } shouldBe listOf(0..0, 1..2)
            batcher.requests.forEach { request ->
                request.images.size shouldBe request.slices.size
                request.currentPageKey shouldBe "chapter:0"
            }

            val decoded = BitmapFactory.decodeByteArray(result.pageBytes, 0, result.pageBytes.size)
            requireNotNull(decoded).let {
                it.width shouldBe 20
                it.height shouldBe 101
                it.recycle()
            }
        } finally {
            engine.close()
            processor.close()
        }
    }

    @Test
    fun progressCanStopAfterOneRangeAndReturnsAPartialJpeg() = runTest {
        val bytes = page(width = 20, height = 101)
        val processor = AscentPageProcessor(bytes, "long-page")
        val batcher = FakeBatcher()
        val engine = AscentA5pLongPageProcessor(batcher)
        val progress = StopAfterFirstRange()

        try {
            val result = engine.process(
                currentPageIndex = 0,
                pageKeys = listOf("chapter:0"),
                encodedPages = listOf(bytes),
                currentProcessor = processor,
                sourceLanguage = "ja",
                targetLanguage = "ar",
                progress = progress,
                showUntranslatedPictures = false,
            )

            requireNotNull(result).let {
                it.complete shouldBe false
                it.completedSliceCount shouldBe 1
                it.totalSliceCount shouldBe 3
                it.pageBytes.isNotEmpty() shouldBe true
            }
            batcher.requests.map { it.selectedRange } shouldBe listOf(0..0)
            progress.wantedCalls shouldBe 2
            progress.partials.size shouldBe 2
            progress.partials.last().first shouldBe "chapter:0"
        } finally {
            engine.close()
            processor.close()
        }
    }

    @Test
    fun switchingLanguageGroupsTrimsThePreviousGroupToItsTwoMostRecentPages() = runTest {
        val batcher = FakeBatcher()
        val engine = AscentA5pLongPageProcessor(batcher)
        val pages = (0..2).map { page(width = 20, height = 101) }
        try {
            pages.forEachIndexed { index, bytes ->
                val processor = AscentPageProcessor(bytes, "A$index")
                try {
                    engine.process(0, listOf("A$index"), listOf(bytes), processor, "ja", "ar", null, true)
                        ?.complete shouldBe true
                } finally {
                    processor.close()
                }
            }
            val bytes = page(width = 20, height = 101)
            val processor = AscentPageProcessor(bytes, "B0")
            try {
                engine.process(0, listOf("B0"), listOf(bytes), processor, "ko", "ar", null, true)
                    ?.complete shouldBe true
            } finally {
                processor.close()
            }

            engine.cachedPartial("ja>ar", "A0") shouldBe null
            (engine.cachedPartial("ja>ar", "A1") != null) shouldBe true
            (engine.cachedPartial("ja>ar", "A2") != null) shouldBe true
            engine.cachedPartial("ko>ar", "B0")?.isNotEmpty() shouldBe true
        } finally {
            engine.close()
        }
    }

    @Test
    fun smallPagesAndPagesOverTheOriginalPixelLimitAreNotHandledByTheSlicePath() = runTest {
        val small = page(width = 20, height = 40)
        val smallProcessor = AscentPageProcessor(small, "small")
        val batcher = FakeBatcher()
        val engine = AscentA5pLongPageProcessor(batcher)

        try {
            engine.process(
                currentPageIndex = 0,
                pageKeys = listOf("small"),
                encodedPages = listOf(small),
                currentProcessor = smallProcessor,
                sourceLanguage = "ja",
                targetLanguage = "ar",
                progress = null,
                showUntranslatedPictures = true,
            ) shouldBe null

            val tooLargeDimensions = AscentImageDimensions.Dimensions(5_000, 5_000)
            val largeBytes = ByteArray(32)
            val largeProcessor = AscentPageProcessor(
                encodedImage = largeBytes,
                pageKey = "large",
                dimensionReader = { tooLargeDimensions },
            )
            val largeEngine = AscentA5pLongPageProcessor(
                batcher = batcher,
                dimensionsAt = { tooLargeDimensions },
            )
            try {
                largeEngine.process(
                    currentPageIndex = 0,
                    pageKeys = listOf("large"),
                    encodedPages = listOf(largeBytes),
                    currentProcessor = largeProcessor,
                    sourceLanguage = "ja",
                    targetLanguage = "ar",
                    progress = null,
                    showUntranslatedPictures = true,
                ) shouldBe null
            } finally {
                largeEngine.close()
                largeProcessor.close()
            }
            batcher.requests.size shouldBe 0
        } finally {
            engine.close()
            smallProcessor.close()
        }
    }

    private fun page(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                bitmap.setPixel(x, y, Color.rgb(y.coerceAtMost(255), 80, 140))
            }
        }
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
