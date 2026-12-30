package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.Closeable

/**
 * Source-backed helper ports from a5p.m241i/m244p/m245q/m246s/m247t/m248u/m249v/
 * m250w/m251x/m252y and m256c.
 *
 * The main a5p.m262o/m263r/m264z coordinators still own the larger scheduling and memory
 * policy; this class preserves the original slice-level operations they call.
 */
internal object AscentA5pSliceSupport {

    data class PageSlice(
        val pageIndex: Int,
        val geometry: AscentSliceGeometry.Slice,
    )

    /**
     * a5p.m241i(): bounds-check the page index and lazily memoize decoded dimensions.
     */
    fun dimensionsAt(
        index: Int,
        encodedPages: List<ByteArray>,
        cache: Array<AscentImageDimensions.Dimensions?>,
    ): AscentImageDimensions.Dimensions? {
        if (index !in encodedPages.indices || index !in cache.indices) return null
        return cache[index] ?: AscentImageDimensions.read(encodedPages[index])?.also {
            cache[index] = it
        }
    }

    /**
     * a5p.m244p(): the unchecked-index variant used only after the caller validated its index.
     */
    fun dimensionsAtValidated(
        index: Int,
        encodedPages: List<ByteArray>,
        cache: Array<AscentImageDimensions.Dimensions?>,
    ): AscentImageDimensions.Dimensions? {
        require(index in encodedPages.indices && index in cache.indices)
        return cache[index] ?: AscentImageDimensions.read(encodedPages[index])?.also {
            cache[index] = it
        }
    }

    /**
     * a5p.m245q(): estimate bytes as width × full height, or width × the selected slice height.
     */
    fun estimatedWorkingBytes(
        dimensions: AscentImageDimensions.Dimensions?,
        selectedSlice: AscentSliceGeometry.Slice?,
    ): Long {
        dimensions ?: return 0L
        val height = selectedSlice?.height ?: dimensions.height
        if (height <= 0) return 0L
        return dimensions.width.toLong() * height.toLong()
    }

    /**
     * a5p.m246s(): obtain the first/last slice of a neighbour only when its width matches
     * the current page width. [lastSlice] chooses the preceding page's bottom slice.
     */
    fun neighbourSlice(
        pageIndex: Int,
        pageCount: Int,
        currentDimensions: AscentImageDimensions.Dimensions,
        keyOf: (Int) -> String,
        dimensionsOf: (Int) -> AscentImageDimensions.Dimensions?,
        lastSlice: Boolean,
    ): PageSlice? {
        if (pageIndex !in 0 until pageCount) return null
        val dimensions = dimensionsOf(pageIndex) ?: return null
        if (dimensions.width != currentDimensions.width) return null
        val count = AscentSliceGeometry.sliceCount(dimensions.width, dimensions.height)
        val sliceIndex = if (lastSlice) count - 1 else 0
        return PageSlice(
            pageIndex = pageIndex,
            geometry = AscentSliceGeometry.slice(
                width = dimensions.width,
                height = dimensions.height,
                key = keyOf(pageIndex),
                index = sliceIndex,
                count = count,
            ),
        )
    }

    /**
     * a5p.m247t(): use the active p4p for the current page; decode an unsliced neighbour once;
     * use a temporary p4p/region decoder for a sliced neighbour.
     */
    fun decodePageSlice(
        currentPageIndex: Int,
        currentProcessor: AscentPageProcessor,
        encodedPages: List<ByteArray>,
        pageSlice: PageSlice,
    ): Bitmap? {
        val slice = pageSlice.geometry
        if (pageSlice.pageIndex == currentPageIndex) {
            return currentProcessor.decodeSlice(slice)
        }
        val encoded = encodedPages.getOrNull(pageSlice.pageIndex) ?: return null

        if (slice.count == 1) {
            if (skipLargeUnsplitNeighbour(currentPageIndex, pageSlice)) return null
            return try {
                BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
            } catch (_: Throwable) {
                null
            }
        }

        val neighbour = AscentPageProcessor(encoded, slice.key.substringBefore('#'))
        return try {
            neighbour.decodeSlice(slice)
        } finally {
            neighbour.close()
        }
    }

    /**
     * a5p.m248u(): composite a region into its original Y offset, recycle the temporary bitmap,
     * clear its preview marker, and report that the working bitmap changed.
     */
    fun compositeSlice(
        processor: AscentPageProcessor,
        destination: Bitmap,
        state: SliceState,
        sliceIndex: Int,
    ): Boolean {
        val layout = processor.layout() ?: return false
        if (sliceIndex !in state.previewOverlayDrawn.indices) return false
        val slice = layout.slices.getOrNull(sliceIndex) ?: return false
        val decoded = processor.decodeSlice(slice) ?: return false
        return try {
            if (!processor.drawSlice(destination, slice, decoded)) {
                false
            } else {
                state.previewOverlayDrawn[sliceIndex] = false
                state.changed = true
                true
            }
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    /**
     * a5p.m249v(): lazily create the mutable full-page working bitmap, then shade each missing
     * slice once when progressive progress exists. The translated-page renderer can later replace
     * those shaded ranges as slices arrive.
     */
    fun workingBitmap(
        processor: AscentPageProcessor,
        state: SliceState,
        originalEncodedPage: ByteArray,
        hasProgress: Boolean,
        showUntranslatedPictures: Boolean,
    ): Bitmap? {
        state.workingBitmap?.let { if (!it.isRecycled) return it }
        val encoded = state.cachedEncodedImage ?: originalEncodedPage
        val bitmap = AscentA5pBitmapCodec.decodeMutableArgb8888(encoded) ?: return null
        state.setWorkingBitmap(bitmap)

        if (hasProgress && !showUntranslatedPictures) {
            val layout = processor.layout() ?: return bitmap
            require(state.translated.size == layout.slices.size) {
                "Slice state must match the decoded page's original slice count"
            }
            for (index in 0 until layout.slices.size) {
                if (state.translated[index] || state.previewOverlayDrawn[index]) continue
                if (drawUntranslatedOverlay(processor, bitmap, layout.slices[index])) {
                    state.previewOverlayDrawn[index] = true
                    state.changed = true
                }
            }
        }
        return bitmap
    }

    /**
     * a5p.m250w(): emit the single "first window not read ahead" message only once.
     */
    fun logFirstWindowNotReadAhead(
        state: SliceState,
        pageKey: String,
        reason: String,
        log: (String) -> Unit,
    ) {
        if (state.firstWindowLogEmitted) return
        state.firstWindowLogEmitted = true
        log("first window of the page below $pageKey not read ahead: $reason")
    }

    /**
     * a5p.m251x(): do not decode a single unsliced neighbouring region larger than six million
     * pixels. The current page itself is never rejected by this predicate.
     */
    fun skipLargeUnsplitNeighbour(
        currentPageIndex: Int,
        pageSlice: PageSlice,
    ): Boolean {
        val slice = pageSlice.geometry
        return pageSlice.pageIndex != currentPageIndex &&
            slice.count == 1 &&
            slice.width.toLong() * slice.height.toLong() > MAX_UNSLICED_NEIGHBOUR_PIXELS
    }

    /**
     * a5p.m252y(): build the selected current-page slice range plus the nearest compatible
     * preceding/following slice. Large unsliced neighbours are omitted.
     */
    fun buildWindowSlices(
        currentPageIndex: Int,
        pageCount: Int,
        pageKey: String,
        currentDimensions: AscentImageDimensions.Dimensions,
        selectedRange: IntRange,
        keyOf: (Int) -> String,
        dimensionsOf: (Int) -> AscentImageDimensions.Dimensions?,
    ): List<PageSlice> {
        val count = AscentSliceGeometry.sliceCount(currentDimensions.width, currentDimensions.height)
        require(selectedRange.first >= 0 && selectedRange.last < count)

        val result = ArrayList<PageSlice>(selectedRange.count() + 2)
        val previous = if (selectedRange.first > 0) {
            PageSlice(
                currentPageIndex,
                AscentSliceGeometry.slice(
                    currentDimensions.width,
                    currentDimensions.height,
                    pageKey,
                    selectedRange.first - 1,
                    count,
                ),
            )
        } else {
            neighbourSlice(
                pageIndex = currentPageIndex - 1,
                pageCount = pageCount,
                currentDimensions = currentDimensions,
                keyOf = keyOf,
                dimensionsOf = dimensionsOf,
                lastSlice = true,
            )
        }
        if (previous != null && !skipLargeUnsplitNeighbour(currentPageIndex, previous)) {
            result += previous
        }

        for (index in selectedRange) {
            result += PageSlice(
                currentPageIndex,
                AscentSliceGeometry.slice(
                    currentDimensions.width,
                    currentDimensions.height,
                    pageKey,
                    index,
                    count,
                ),
            )
        }

        val next = if (selectedRange.last < count - 1) {
            PageSlice(
                currentPageIndex,
                AscentSliceGeometry.slice(
                    currentDimensions.width,
                    currentDimensions.height,
                    pageKey,
                    selectedRange.last + 1,
                    count,
                ),
            )
        } else {
            neighbourSlice(
                pageIndex = currentPageIndex + 1,
                pageCount = pageCount,
                currentDimensions = currentDimensions,
                keyOf = keyOf,
                dimensionsOf = dimensionsOf,
                lastSlice = false,
            )
        }
        if (next != null && !skipLargeUnsplitNeighbour(currentPageIndex, next)) {
            result += next
        }
        return result
    }

    /**
     * a5p.m256c(): cover an untranslated region with the source's downsampled image and
     * translucent 0x55808080 overlay. If the sampled region decode fails, crop through p4p
     * and scale down to 1/32 before drawing.
     */
    private fun drawUntranslatedOverlay(
        processor: AscentPageProcessor,
        destination: Bitmap,
        slice: AscentSliceGeometry.Slice,
    ): Boolean {
        val sample = try {
            val decoder = BitmapRegionDecoder.newInstance(
                processorEncodedBytes(processor),
                0,
                processorEncodedBytes(processor).size,
                false,
            )
            decoder?.let {
                try {
                    it.decodeRegion(
                        Rect(0, slice.top, slice.width, slice.bottom),
                        BitmapFactory.Options().apply { inSampleSize = OVERLAY_SAMPLE_SIZE },
                    )
                } finally {
                    it.recycle()
                }
            }
        } catch (_: Throwable) {
            null
        }

        val overlayBitmap = sample ?: run {
            val fullResolution = processor.decodeSlice(slice) ?: return false
            try {
                Bitmap.createScaledBitmap(
                    fullResolution,
                    maxOf(1, slice.width / OVERLAY_SAMPLE_SIZE),
                    maxOf(1, slice.height / OVERLAY_SAMPLE_SIZE),
                    true,
                )
            } catch (_: Throwable) {
                null
            }?.also { scaled ->
                if (scaled !== fullResolution && !fullResolution.isRecycled) fullResolution.recycle()
            } ?: run {
                if (!fullResolution.isRecycled) fullResolution.recycle()
                return false
            }
        }

        return try {
            val rect = Rect(0, slice.top, slice.width, slice.bottom)
            Canvas(destination).apply {
                drawBitmap(overlayBitmap, null, rect, Paint(Paint.ANTI_ALIAS_FLAG))
                drawRect(rect, Paint().apply { color = UNTRANSLATED_OVERLAY_COLOR })
            }
            true
        } finally {
            if (!overlayBitmap.isRecycled) overlayBitmap.recycle()
        }
    }

    /**
     * Kept internal for the source-faithful preview-overlay helper; the bytes are the same
     * immutable encoded image owned by AscentPageProcessor.
     */
    private fun processorEncodedBytes(processor: AscentPageProcessor): ByteArray =
        processor.encodedImageForA5p()

    const val MAX_UNSLICED_NEIGHBOUR_PIXELS = 6_000_000L
    const val OVERLAY_SAMPLE_SIZE = 32
    const val UNTRANSLATED_OVERLAY_COLOR = 0x55808080
}

/** State represented by the original a5p/l4p slice arrays and working bitmap fields. */
internal class SliceState(
    sliceCount: Int,
    var cachedEncodedImage: ByteArray? = null,
) : Closeable {
    val translated = BooleanArray(sliceCount)
    val previewOverlayDrawn = BooleanArray(sliceCount)
    var workingBitmap: Bitmap? = null
        private set
    var changed: Boolean = false
    internal var firstWindowLogEmitted: Boolean = false

    internal fun setWorkingBitmap(bitmap: Bitmap) {
        workingBitmap = bitmap
    }

    override fun close() {
        workingBitmap?.let { if (!it.isRecycled) it.recycle() }
        workingBitmap = null
    }
}
