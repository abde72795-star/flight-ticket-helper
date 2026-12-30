package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap

/**
 * Bridges the a5p long-page window into the same PageTranslator strip contract used by
 * PageTranslation (a5p.m263r -> x4p -> woh.F2/E2 -> a5p.m262o).
 *
 * The current-page selected slice run is the core interval. Its first slice is the requested
 * item (want); adjacent page/slice descriptors remain ordered context around that interval.
 * Remaining encoded pages are forwarded separately so the source m262o implementation can
 * apply its own bounded continuation/stitch window.
 *
 * Returned bitmaps are owned by AscentA5pLongPageProcessor. Input bitmaps remain owned by the
 * processor and are never recycled here.
 */
internal class AscentA5pLongPageTranslationBatcher(
    private val translator: AscentPageTranslator,
    private val imageCodec: AscentTranslationImageCodec,
) : AscentA5pLongPageBatcher {

    override suspend fun translate(
        request: AscentA5pLongPageBatcher.Request,
    ): Map<String, Bitmap?>? {
        if (request.slices.isEmpty() || request.slices.size != request.images.size) return null
        if (request.nextKeys.size != request.nextImages.size) return null
        if (request.images.any(Bitmap::isRecycled)) return null

        val keys = request.slices.map { it.geometry.key }
        if (keys.any(String::isBlank) || keys.distinct().size != keys.size) return null
        if (request.nextKeys.any(String::isBlank) || request.nextKeys.distinct().size != request.nextKeys.size) return null
        if (request.nextKeys.any { it in keys }) return null
        if (request.nextImages.any(ByteArray::isEmpty)) return null

        val selected = request.slices.withIndex()
            .filter { (_, slice) ->
                slice.pageIndex == request.currentPageIndex &&
                    slice.geometry.index in request.selectedRange
            }

        // The selected range must be present as one contiguous run in the image/key arrays.
        // The processor already treats a failed current-page decode as fatal for that range;
        // re-check the invariant here before dispatching any OCR or translation work.
        if (selected.size != request.selectedRange.count()) return null
        val coreFrom = selected.firstOrNull()?.index ?: return null
        val coreTo = selected.last().index + 1
        if (selected.indices.any { offset -> selected[offset].index != coreFrom + offset }) return null
        if (selected.indices.any { offset ->
                selected[offset].value.geometry.index != request.selectedRange.first + offset
            }
        ) {
            return null
        }

        val encodedImages = ArrayList<ByteArray>(request.images.size)
        for (bitmap in request.images) {
            val encoded = imageCodec.encode(bitmap) ?: return null
            if (encoded.isEmpty()) return null
            encodedImages += encoded
        }

        val progress = request.progress ?: NO_OP_PROGRESS
        val translated = translator.translateStrip(
            keys = keys,
            images = encodedImages,
            want = coreFrom,
            coreFrom = coreFrom,
            coreTo = coreTo,
            sourceLanguage = request.sourceLanguage,
            targetLanguage = request.targetLanguage,
            moreAbove = request.moreAbove,
            moreBelow = request.moreBelow,
            progress = progress,
            nextKeys = request.nextKeys,
            nextImages = request.nextImages,
        ) ?: return null

        val acceptedKeys = keys.toSet() + request.nextKeys
        val unknownKeys = translated.keys - acceptedKeys
        if (unknownKeys.isNotEmpty()) return null

        val decoded = LinkedHashMap<String, Bitmap?>()
        try {
            for ((index, key) in keys.withIndex()) {
                val translatedBytes = translated[key] ?: continue
                // PageTranslator's empty-byte result is its explicit no-translation sentinel:
                // keep the original image and let the caller mark that slice as completed.
                val outputBytes = if (translatedBytes.isEmpty()) encodedImages[index] else translatedBytes
                decoded[key] = imageCodec.decode(outputBytes)
            }
            for ((index, key) in request.nextKeys.withIndex()) {
                val translatedBytes = translated[key] ?: continue
                // Match current-strip semantics: an empty output is a completed no-text page,
                // not a missing result. Keep its original encoded image for the reader callback.
                val outputBytes = if (translatedBytes.isEmpty()) {
                    request.nextImages[index]
                } else {
                    translatedBytes
                }
                decoded[key] = imageCodec.decode(outputBytes)
            }
            return decoded
        } catch (error: Throwable) {
            decoded.values.forEach { bitmap ->
                if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
            }
            throw error
        }
    }

    private companion object {
        val NO_OP_PROGRESS = object : AscentPageTranslator.Progress {
            override fun readingAt(): Float = 0f
            override fun wanted(part: Float): Boolean = true
            override fun soFar(key: String, image: ByteArray) = Unit
        }
    }
}
