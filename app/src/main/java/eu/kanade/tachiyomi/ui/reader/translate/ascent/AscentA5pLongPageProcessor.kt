package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.Closeable
import java.util.LinkedHashMap

/**
 * Batch boundary used by a5p.m263r -> x4p -> woh.F2/E2.
 *
 * The implementation must process the complete source window in one Ascent batch. It must not
 * split the request into independent cloud requests. Returned bitmaps are caller-owned.
 */
internal fun interface AscentA5pLongPageBatcher {
    suspend fun translate(request: Request): Map<String, Bitmap?>?

    data class Request(
        val currentPageIndex: Int,
        val currentPageKey: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val pageWidth: Int,
        val pageHeight: Int,
        val selectedRange: IntRange,
        val slices: List<AscentA5pSliceSupport.PageSlice>,
        val images: List<Bitmap>,
        val moreAbove: Boolean,
        val moreBelow: Boolean,
        val progress: AscentPageTranslator.Progress?,
        /** Encoded pages beyond the last page represented in [slices], for m262o continuation. */
        val nextKeys: List<String> = emptyList(),
        val nextImages: List<ByteArray> = emptyList(),
    ) {
        init {
            require(slices.size == images.size)
            require(nextKeys.size == nextImages.size)
        }
    }
}

/**
 * Kotlin port of a5p.m263r's long-page controller.
 *
 * Owns per-language and per-page LRU state, current/neighbor slice decoding, f5r priority,
 * progressive compositing, partial JPEGs and source cache bounds. The injected batcher is the
 * hand-off to x4p/woh's complete-window OCR and rendering path.
 */
internal class AscentA5pLongPageProcessor(
    private val batcher: AscentA5pLongPageBatcher,
    private val dimensionsAt: (ByteArray) -> AscentImageDimensions.Dimensions? = AscentImageDimensions::read,
    private val onNeighborTranslated: (String, ByteArray) -> Unit = { _, _ -> },
    private val log: (String) -> Unit = {},
) : Closeable {

    data class Result(
        val pageKey: String,
        /** Empty bytes are Ascent's explicit "not completed" sentinel. */
        val pageBytes: ByteArray,
        val complete: Boolean,
        val completedSliceCount: Int,
        val totalSliceCount: Int,
        val neighborPages: Map<String, ByteArray>,
    )

    private data class PageState(
        val dimensions: AscentImageDimensions.Dimensions,
        val slices: SliceState,
        var runsRead: Int = 0,
        var lastPartial: ByteArray? = null,
    ) : Closeable {
        override fun close() = slices.close()
    }

    private val lock = Any()
    private var activeGroupKey: String? = null

    /** Source q4p outer LRU: four language/cache groups. */
    private val groups =
        object : LinkedHashMap<String, LinkedHashMap<String, PageState>>(OUTER_CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, LinkedHashMap<String, PageState>>?,
            ): Boolean {
                if (size <= OUTER_CACHE_SIZE) return false
                eldest?.value?.values?.forEach(PageState::close)
                return true
            }
        }

    fun cachedPartial(groupKey: String, pageKey: String): ByteArray? = synchronized(lock) {
        groups[groupKey]?.get(pageKey)?.lastPartial
    }

    /**
     * Processes the long page. [currentProcessor] remains alive for the full call so every
     * current-page slice shares one p4p decoder and its one full-image fallback bitmap.
     */
    suspend fun process(
        currentPageIndex: Int,
        pageKeys: List<String>,
        encodedPages: List<ByteArray>,
        currentProcessor: AscentPageProcessor,
        sourceLanguage: String,
        targetLanguage: String,
        progress: AscentPageTranslator.Progress?,
        showUntranslatedPictures: Boolean,
    ): Result? {
        if (pageKeys.isEmpty() || pageKeys.size != encodedPages.size) return null
        if (currentPageIndex !in encodedPages.indices) return null

        val currentBytes = encodedPages[currentPageIndex]
        val dimensions = dimensionsAt(currentBytes) ?: return null
        val sliceCount = AscentSliceGeometry.sliceCount(dimensions.width, dimensions.height)
        if (sliceCount < 2) return null

        val area = dimensions.width.toLong() * dimensions.height.toLong()
        if (area > MAX_LONG_PAGE_PIXELS) return null

        val pageKey = pageKeys[currentPageIndex]
        val groupKey = "$sourceLanguage>$targetLanguage"
        val state = getOrCreateState(groupKey, pageKey, dimensions, sliceCount)
        val readingAt = progress?.readingAt() ?: 0f
        val ranges = AscentA5pSliceRangePlanner.pendingRanges(
            sliceCount = sliceCount,
            readingAt = readingAt,
            alreadyDone = state.slices.translated,
        )

        val dimensionCache = arrayOfNulls<AscentImageDimensions.Dimensions>(encodedPages.size)
        dimensionCache[currentPageIndex] = dimensions
        val dimensionLookup: (Int) -> AscentImageDimensions.Dimensions? = { index ->
            if (index !in encodedPages.indices) {
                null
            } else {
                AscentA5pSliceSupport.dimensionsAt(index, encodedPages, dimensionCache)
            }
        }

        val neighborPages = LinkedHashMap<String, ByteArray>()
        var stopReason = ""
        val beganAt = android.os.SystemClock.uptimeMillis()

        for (range in ranges) {
            val window = AscentA5pSliceSupport.buildWindowSlices(
                currentPageIndex = currentPageIndex,
                pageCount = encodedPages.size,
                pageKey = pageKey,
                currentDimensions = dimensions,
                selectedRange = range,
                keyOf = { index -> pageKeys[index] },
                dimensionsOf = dimensionLookup,
            )

            val top = sliceTop(dimensions.height, sliceCount, range.first)
            val bottom = sliceBottom(dimensions.height, sliceCount, range.last)
            val fraction = ((top + bottom) / 2f) / dimensions.height.toFloat()
            if (progress != null && !progress.wanted(fraction)) {
                stopReason = "left for now"
                break
            }

            val decoded = ArrayList<Bitmap>(window.size)
            val decodedSlices = ArrayList<AscentA5pSliceSupport.PageSlice>(window.size)
            try {
                var selectedDecodeFailed = false
                for (slice in window) {
                    val bitmap = AscentA5pSliceSupport.decodePageSlice(
                        currentPageIndex = currentPageIndex,
                        currentProcessor = currentProcessor,
                        encodedPages = encodedPages,
                        pageSlice = slice,
                    )
                    if (bitmap == null) {
                        if (slice.pageIndex == currentPageIndex && slice.geometry.index in range) {
                            selectedDecodeFailed = true
                            break
                        }
                        continue
                    }
                    decoded += bitmap
                    decodedSlices += slice
                }

                if (selectedDecodeFailed) {
                    stopReason = "current slice could not be decoded"
                    break
                }
                if (decoded.isEmpty()) {
                    stopReason = "no slices could be decoded"
                    break
                }

                val request = AscentA5pLongPageBatcher.Request(
                    currentPageIndex = currentPageIndex,
                    currentPageKey = pageKey,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    pageWidth = dimensions.width,
                    pageHeight = dimensions.height,
                    selectedRange = range,
                    slices = decodedSlices,
                    images = decoded,
                    moreAbove = window.firstOrNull()?.let {
                        it.geometry.top > 0 || it.pageIndex > 0
                    } ?: false,
                    moreBelow = window.lastOrNull()?.let {
                        it.geometry.bottom < (dimensionLookup(it.pageIndex)?.height ?: it.geometry.bottom) ||
                            it.pageIndex < encodedPages.lastIndex
                    } ?: false,
                    progress = progress,
                    // m262o receives the continuation after its current strip window separately.
                    // Keep the exact page order and encoded bytes; m262o applies its own window
                    // and pixel-budget decisions before recursively extending the request.
                    nextKeys = pageKeys.drop((decodedSlices.lastOrNull()?.pageIndex ?: currentPageIndex) + 1),
                    nextImages = encodedPages.drop((decodedSlices.lastOrNull()?.pageIndex ?: currentPageIndex) + 1),
                )

                val translated = batcher.translate(request) ?: continue
                var working = state.slices.workingBitmap
                val successfulCurrentSlices = ArrayList<Int>()

                translated.forEach { (sliceKey, translatedBitmap) ->
                    if (translatedBitmap == null) return@forEach
                    try {
                        val descriptorIndex = decodedSlices.indexOfFirst {
                            it.geometry.key == sliceKey
                        }
                        if (descriptorIndex < 0) {
                            // m262o may return a completed continuation page that was supplied
                            // through nextKeys/nextImages rather than the current slice window.
                            if (sliceKey in request.nextKeys) {
                                val nextIndex = pageKeys.indexOf(sliceKey)
                                if (nextIndex > currentPageIndex) {
                                    val neighborBytes = AscentA5pBitmapCodec.encodeJpeg92(translatedBitmap)
                                    neighborPages[sliceKey] = neighborBytes
                                    onNeighborTranslated(sliceKey, neighborBytes)
                                }
                            }
                            return@forEach
                        }
                        val descriptor = decodedSlices[descriptorIndex]
                        val slice = descriptor.geometry

                        if (descriptor.pageIndex == currentPageIndex) {
                            if (slice.index !in range) return@forEach
                            if (working == null) {
                                working = AscentA5pSliceSupport.workingBitmap(
                                    processor = currentProcessor,
                                    state = state.slices,
                                    originalEncodedPage = currentBytes,
                                    hasProgress = true,
                                    showUntranslatedPictures = showUntranslatedPictures,
                                )
                            }
                            val destination = working ?: return@forEach
                            Canvas(destination).drawBitmap(
                                translatedBitmap,
                                null,
                                Rect(0, slice.top, dimensions.width, slice.bottom),
                                Paint(),
                            )
                            state.slices.translated[slice.index] = true
                            state.slices.previewOverlayDrawn[slice.index] = false
                            state.slices.changed = true
                            successfulCurrentSlices += slice.index
                        } else if (slice.count == 1) {
                            val neighborBytes = AscentA5pBitmapCodec.encodeJpeg92(translatedBitmap)
                            neighborPages[pageKeys[descriptor.pageIndex]] = neighborBytes
                            onNeighborTranslated(pageKeys[descriptor.pageIndex], neighborBytes)
                        }
                    } finally {
                        if (!translatedBitmap.isRecycled && translatedBitmap !in decoded) {
                            translatedBitmap.recycle()
                        }
                    }
                }

                if (successfulCurrentSlices.isNotEmpty()) {
                    state.runsRead++
                    val preview = state.slices.workingBitmap
                    if (preview != null && !preview.isRecycled) {
                        val partial = AscentA5pBitmapCodec.encodeJpeg92(preview)
                        state.lastPartial = partial
                        progress?.soFar(pageKey, partial)
                    }
                }
            } finally {
                decoded.forEach { if (!it.isRecycled) it.recycle() }
            }
        }

        var working = state.slices.workingBitmap
        val doneCount = state.slices.translated.count { it }
        val complete = doneCount == sliceCount

        // m263r removes temporary grey preview overlays before caching or returning the page.
        if (working == null && doneCount > 0) {
            working = AscentA5pBitmapCodec.decodeMutableArgb8888(currentBytes)
            if (working != null) state.slices.setWorkingBitmap(working)
        }
        if (working != null && !working.isRecycled) {
            for (index in state.slices.previewOverlayDrawn.indices) {
                if (state.slices.previewOverlayDrawn[index]) {
                    AscentA5pSliceSupport.compositeSlice(
                        processor = currentProcessor,
                        destination = working,
                        state = state.slices,
                        sliceIndex = index,
                    )
                }
            }
            val encoded = AscentA5pBitmapCodec.encodeJpeg92(working)
            state.lastPartial = encoded
            if (doneCount > 0) progress?.soFar(pageKey, encoded)
        }

        val returned = when {
            complete -> state.lastPartial ?: currentBytes
            doneCount > 0 && state.lastPartial != null -> state.lastPartial!!
            else -> ByteArray(0)
        }
        val stopSuffix = if (stopReason.isEmpty()) "" else ", stopped ($stopReason)"
        val elapsed = android.os.SystemClock.uptimeMillis() - beganAt
        log(
            "tall page ${dimensions.width}x${dimensions.height}: " +
                "$sliceCount slice(s), ${state.runsRead} run(s) read, " +
                "$doneCount slice(s) done$stopSuffix, $elapsed ms",
        )

        return Result(
            pageKey = pageKey,
            pageBytes = returned,
            complete = complete,
            completedSliceCount = doneCount,
            totalSliceCount = sliceCount,
            neighborPages = neighborPages,
        )
    }

    private fun getOrCreateState(
        groupKey: String,
        pageKey: String,
        dimensions: AscentImageDimensions.Dimensions,
        sliceCount: Int,
    ): PageState = synchronized(lock) {
        if (activeGroupKey != groupKey) {
            activeGroupKey?.let { previousKey ->
                groups[previousKey]?.let { previousGroup ->
                    while (previousGroup.size > PREVIOUS_GROUP_RETAINED_PAGES) {
                        val eldest = previousGroup.entries.iterator().next()
                        eldest.value.close()
                        previousGroup.remove(eldest.key)
                    }
                }
            }
            activeGroupKey = groupKey
        }
        val group = groups.getOrPut(groupKey) { LinkedHashMap(INNER_CACHE_SIZE, 0.75f, true) }
        val existing = group[pageKey]
        if (
            existing != null &&
            existing.dimensions == dimensions &&
            existing.slices.translated.size == sliceCount
        ) {
            return@synchronized existing
        }
        existing?.close()
        val created = PageState(
            dimensions = dimensions,
            slices = SliceState(sliceCount),
        )
        group[pageKey] = created
        while (group.size > INNER_CACHE_SIZE) {
            val eldest = group.entries.iterator().next()
            eldest.value.close()
            group.remove(eldest.key)
        }
        created
    }

    private fun sliceTop(height: Int, count: Int, index: Int): Int =
        if (index <= 0) 0 else ((height.toLong() * index) / count).toInt() and -2

    private fun sliceBottom(height: Int, count: Int, index: Int): Int =
        if (index >= count - 1) height
        else ((height.toLong() * (index + 1)) / count).toInt() and -2

    override fun close() = synchronized(lock) {
        groups.values.forEach { it.values.forEach(PageState::close) }
        groups.clear()
        activeGroupKey = null
    }

    companion object {
        const val OUTER_CACHE_SIZE = 4
        const val INNER_CACHE_SIZE = 8
        const val PREVIOUS_GROUP_RETAINED_PAGES = 2
        const val MAX_LONG_PAGE_PIXELS = 20_000_000L
    }
}
