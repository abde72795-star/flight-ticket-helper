package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AscentA5pSliceSupportTest {

    @Test
    fun dimensionsAtCachesOnlyValidDecodedDimensions() {
        val image = page(20, 100)
        val images = listOf(image)
        val cache = arrayOfNulls<AscentImageDimensions.Dimensions>(1)

        val first = AscentA5pSliceSupport.dimensionsAt(0, images, cache)
        first?.width shouldBe 20
        first?.height shouldBe 100
        AscentA5pSliceSupport.dimensionsAt(0, images, cache) shouldBe first
        AscentA5pSliceSupport.dimensionsAt(-1, images, cache) shouldBe null
        AscentA5pSliceSupport.dimensionsAt(1, images, cache) shouldBe null
    }

    @Test
    fun estimatedWorkingPixelsUsesTheSelectedSliceHeight() {
        val dimensions = AscentImageDimensions.Dimensions(80, 600)
        val geometry = AscentSliceGeometry.slice(80, 600, "p", 1, 3)

        AscentA5pSliceSupport.estimatedWorkingPixels(dimensions, null) shouldBe 48_000L
        AscentA5pSliceSupport.estimatedWorkingPixels(dimensions, geometry) shouldBe
            80L * geometry.height.toLong()
    }

    @Test
    fun neighbourSliceRequiresMatchingPageWidthAndChoosesItsLastOrFirstSlice() {
        val dimensions = AscentImageDimensions.Dimensions(80, 600)
        val map = mapOf(
            0 to AscentImageDimensions.Dimensions(80, 600),
            1 to AscentImageDimensions.Dimensions(100, 400),
        )

        val previous = AscentA5pSliceSupport.neighbourSlice(
            pageIndex = 0,
            pageCount = 2,
            currentDimensions = dimensions,
            keyOf = { "page:$it" },
            dimensionsOf = map::get,
            lastSlice = true,
        )
        previous?.pageIndex shouldBe 0
        previous?.geometry?.index shouldBe 2

        val differentWidth = AscentA5pSliceSupport.neighbourSlice(
            pageIndex = 1,
            pageCount = 2,
            currentDimensions = dimensions,
            keyOf = { "page:$it" },
            dimensionsOf = map::get,
            lastSlice = false,
        )
        differentWidth shouldBe null
    }

    @Test
    fun largeUnsplitNeighbourIsSkippedButCurrentPageIsNeverSkipped() {
        val large = AscentSliceGeometry.Slice(
            index = 0,
            count = 1,
            key = "large",
            top = 0,
            bottom = 3_000,
            width = 3_000,
        )
        AscentA5pSliceSupport.skipLargeUnsplitNeighbour(
            currentPageIndex = 0,
            pageSlice = AscentA5pSliceSupport.PageSlice(1, large),
        ) shouldBe true
        AscentA5pSliceSupport.skipLargeUnsplitNeighbour(
            currentPageIndex = 1,
            pageSlice = AscentA5pSliceSupport.PageSlice(1, large),
        ) shouldBe false
    }

    @Test
    fun currentAndNeighbourPagesDecodeWithTheirOriginalSliceRules() {
        val currentBytes = page(20, 101)
        val neighbourBytes = page(20, 101)
        val current = AscentPageProcessor(currentBytes, "current")
        val descriptor = AscentSliceGeometry.slice(20, 101, "neighbour", 2, 3)
        val decoded = AscentA5pSliceSupport.decodePageSlice(
            currentPageIndex = 0,
            currentProcessor = current,
            encodedPages = listOf(currentBytes, neighbourBytes),
            pageSlice = AscentA5pSliceSupport.PageSlice(1, descriptor),
        )

        decoded?.width shouldBe 20
        decoded?.height shouldBe descriptor.height
        decoded?.getPixel(0, 0) shouldBe Color.rgb(descriptor.top.coerceAtMost(255), 70, 120)
        decoded?.recycle()
        current.close()
    }

    @Test
    fun compositeSliceReleasesDecodedBitmapAndClearsItsPreviewMarker() {
        val encoded = page(20, 101)
        val processor = AscentPageProcessor(encoded, "page")
        val layout = requireNotNull(processor.layout())
        val destination = Bitmap.createBitmap(20, 101, Bitmap.Config.ARGB_8888)
        val state = SliceState(layout.slices.size)
        state.previewOverlayDrawn[1] = true

        AscentA5pSliceSupport.compositeSlice(processor, destination, state, 1) shouldBe true
        state.previewOverlayDrawn[1] shouldBe false
        state.changed shouldBe true
        destination.getPixel(0, layout.slices[1].top) shouldBe
            Color.rgb(layout.slices[1].top.coerceAtMost(255), 70, 120)

        state.close()
        destination.recycle()
        processor.close()
    }

    @Test
    fun workingBitmapCreatesAndMarksUntranslatedPreviewOnlyOnce() {
        val encoded = page(64, 400)
        val processor = AscentPageProcessor(encoded, "tall")
        val layout = requireNotNull(processor.layout())
        val state = SliceState(layout.slices.size)

        val bitmap = AscentA5pSliceSupport.workingBitmap(
            processor = processor,
            state = state,
            originalEncodedPage = encoded,
            hasProgress = true,
            showUntranslatedPictures = false,
        )
        requireNotNull(bitmap)
        state.previewOverlayDrawn.all { it } shouldBe true
        state.changed shouldBe true

        val reused = AscentA5pSliceSupport.workingBitmap(
            processor = processor,
            state = state,
            originalEncodedPage = encoded,
            hasProgress = true,
            showUntranslatedPictures = false,
        )
        (reused === bitmap) shouldBe true

        state.close()
        processor.close()
    }

    @Test
    fun buildWindowSlicesAddsNeighbouringSlicesAtRangeBoundaries() {
        val current = AscentImageDimensions.Dimensions(80, 600)
        val pageDims = mapOf(
            0 to current,
            1 to current,
        )
        val previousContext = AscentA5pSliceSupport.buildWindowSlices(
            currentPageIndex = 0,
            pageCount = 2,
            pageKey = "page:0",
            currentDimensions = current,
            selectedRange = 0..0,
            keyOf = { "page:$it" },
            dimensionsOf = pageDims::get,
        )
        previousContext.map { it.pageIndex to it.geometry.index } shouldBe
            listOf(0 to 0, 0 to 1)

        val finalContext = AscentA5pSliceSupport.buildWindowSlices(
            currentPageIndex = 0,
            pageCount = 2,
            pageKey = "page:0",
            currentDimensions = current,
            selectedRange = 2..2,
            keyOf = { "page:$it" },
            dimensionsOf = pageDims::get,
        )
        finalContext.map { it.pageIndex to it.geometry.index } shouldBe
            listOf(0 to 1, 0 to 2, 1 to 0)
    }

    @Test
    fun firstWindowNotReadAheadIsLoggedOnlyOncePerSliceState() {
        val state = SliceState(1)
        val messages = mutableListOf<String>()

        AscentA5pSliceSupport.logFirstWindowNotReadAhead(state, "page:1", "not ready", messages::add)
        AscentA5pSliceSupport.logFirstWindowNotReadAhead(state, "page:1", "still not ready", messages::add)

        messages.size shouldBe 1
        messages.single() shouldBe "first window of the page below page:1 not read ahead: not ready"
        state.close()
    }

    private fun page(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                bitmap.setPixel(x, y, Color.rgb(y.coerceAtMost(255), 70, 120))
            }
        }
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
