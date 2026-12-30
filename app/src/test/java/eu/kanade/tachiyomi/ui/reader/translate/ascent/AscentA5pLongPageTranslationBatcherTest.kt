package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentA5pLongPageTranslationBatcherTest {

    private class FakeCodec : AscentTranslationImageCodec {
        val decodedInputs = mutableListOf<ByteArray>()

        override fun encode(bitmap: Bitmap): ByteArray? =
            byteArrayOf(Color.red(bitmap.getPixel(0, 0)).toByte())

        override fun decode(image: ByteArray): Bitmap? {
            if (image.isEmpty()) return null
            decodedInputs += image.copyOf()
            return Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(image[0].toInt() and 0xff, 10, 20))
            }
        }
    }

    @Test
    fun forwardsTheWholeOrderedSliceWindowAndPreservesTheCoreRange() = runTest {
        val codec = FakeCodec()
        val images = listOf(10, 11, 12, 13).map(::bitmap)
        var captured: AscentA5pLongPageBatcher.Request? = null
        var progressCalls = 0
        val progress = object : AscentPageTranslator.Progress {
            override fun readingAt(): Float = 0.5f
            override fun wanted(part: Float): Boolean {
                progressCalls++
                return true
            }

            override fun soFar(key: String, image: ByteArray) = Unit
        }
        val translator = object : AscentPageTranslator {
            override suspend fun translate(
                image: ByteArray,
                key: String,
                sourceLanguage: String,
            ): ByteArray? = error("Single-page translation must not be used for a long-page strip")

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
            ): Map<String, ByteArray>? {
                captured = AscentA5pLongPageBatcher.Request(
                    currentPageIndex = 0,
                    currentPageKey = "page",
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    pageWidth = 20,
                    pageHeight = 100,
                    selectedRange = 1..2,
                    slices = slices(),
                    images = emptyList(),
                    moreAbove = moreAbove,
                    moreBelow = moreBelow,
                    progress = progress,
                )
                keys shouldBe listOf("page#0/4", "page#1/4", "page#2/4", "page#3/4")
                images.map { it.single().toInt() and 0xff } shouldBe listOf(10, 11, 12, 13)
                want shouldBe 1
                coreFrom shouldBe 1
                coreTo shouldBe 3
                sourceLanguage shouldBe "ja"
                targetLanguage shouldBe "ar"
                moreAbove shouldBe true
                moreBelow shouldBe false
                nextKeys shouldBe emptyList()
                nextImages shouldBe emptyList()
                progress.readingAt() shouldBe 0.5f
                progress.wanted(0.4f) shouldBe true
                progress.soFar("page#1/4", byteArrayOf(1))
                return mapOf(
                    "page#0/4" to byteArrayOf(50),
                    "page#1/4" to byteArrayOf(),
                    "page#2/4" to byteArrayOf(77),
                )
            }
        }
        val batcher = AscentA5pLongPageTranslationBatcher(translator, codec)

        val result = batcher.translate(
            request(
                images = images,
                slices = slices(),
                selectedRange = 1..2,
                progress = progress,
                moreAbove = true,
                moreBelow = false,
            ),
        )

        requireNotNull(result).keys.toList() shouldBe listOf("page#0/4", "page#1/4", "page#2/4")
        codec.decodedInputs.map { it.single().toInt() and 0xff } shouldBe listOf(50, 11, 77)
        result?.get("page#0/4")?.getPixel(0, 0)?.let(Color::red) shouldBe 50
        result?.get("page#1/4")?.getPixel(0, 0)?.let(Color::red) shouldBe 11
        result?.get("page#2/4")?.getPixel(0, 0)?.let(Color::red) shouldBe 77
        result?.values?.filterNotNull()?.forEach(Bitmap::recycle)
        images.forEach(Bitmap::recycle)
        progressCalls shouldBe 0 // The batcher forwards progress; the translator owns its callbacks.
        captured?.currentPageKey shouldBe "page"
    }

    @Test
    fun rejectsNonContiguousSelectedSlicesBeforeCallingTranslator() = runTest {
        val images = listOf(10, 11, 12).map(::bitmap)
        var calls = 0
        val translator = recordingTranslator {
            calls++
            emptyMap()
        }
        val brokenSlices = listOf(
            slice(index = 0, key = "page#0/3"),
            slice(index = 2, key = "page#2/3"),
            slice(index = 1, key = "page#1/3"),
        )
        val batcher = AscentA5pLongPageTranslationBatcher(translator, FakeCodec())

        val result = batcher.translate(
            request(
                images = images,
                slices = brokenSlices,
                selectedRange = 1..2,
            ),
        )

        result shouldBe null
        calls shouldBe 0
        images.forEach(Bitmap::recycle)
    }

    @Test
    fun rejectsInvalidStripKeysAndRecycledBitmaps() = runTest {
        var calls = 0
        val translator = recordingTranslator {
            calls++
            emptyMap()
        }
        val invalidKeys = slices().toMutableList().also {
            it[1] = it[1].copy(geometry = it[1].geometry.copy(key = " "))
        }
        val batcher = AscentA5pLongPageTranslationBatcher(translator, FakeCodec())
        val invalidKeyImages = listOf(1, 2, 3, 4).map(::bitmap)
        batcher.translate(request(invalidKeyImages, invalidKeys, 1..2)) shouldBe null
        invalidKeyImages.forEach(Bitmap::recycle)

        val recycledImages = listOf(1, 2, 3, 4).map(::bitmap)
        recycledImages[2].recycle()
        batcher.translate(request(recycledImages, slices(), 1..2)) shouldBe null
        calls shouldBe 0
        recycledImages.filterNot(Bitmap::isRecycled).forEach(Bitmap::recycle)
    }

    private fun recordingTranslator(
        onStrip: suspend () -> Map<String, ByteArray>?,
    ) = object : AscentPageTranslator {
        override suspend fun translate(image: ByteArray, key: String, sourceLanguage: String): ByteArray? =
            error("Unexpected single-page call")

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
        ): Map<String, ByteArray>? = onStrip()
    }

    private fun request(
        images: List<Bitmap>,
        slices: List<AscentA5pSliceSupport.PageSlice>,
        selectedRange: IntRange,
        progress: AscentPageTranslator.Progress? = null,
        moreAbove: Boolean = false,
        moreBelow: Boolean = false,
    ) = AscentA5pLongPageBatcher.Request(
        currentPageIndex = 0,
        currentPageKey = "page",
        sourceLanguage = "ja",
        targetLanguage = "ar",
        pageWidth = 20,
        pageHeight = 100,
        selectedRange = selectedRange,
        slices = slices,
        images = images,
        moreAbove = moreAbove,
        moreBelow = moreBelow,
        progress = progress,
    )

    private fun slices(): List<AscentA5pSliceSupport.PageSlice> =
        (0..3).map { index ->
            AscentA5pSliceSupport.PageSlice(
                pageIndex = 0,
                geometry = AscentSliceGeometry.Slice(
                    index = index,
                    count = 4,
                    key = "page#$index/4",
                    top = index * 25,
                    bottom = (index + 1) * 25,
                    width = 20,
                ),
            )
        }

    private fun slice(index: Int, key: String) =
        AscentA5pSliceSupport.PageSlice(
            pageIndex = 0,
            geometry = AscentSliceGeometry.Slice(
                index = index,
                count = 3,
                key = key,
                top = index * 30,
                bottom = (index + 1) * 30,
                width = 20,
            ),
        )

    private fun bitmap(red: Int): Bitmap =
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(red, 10, 20))
        }
}
