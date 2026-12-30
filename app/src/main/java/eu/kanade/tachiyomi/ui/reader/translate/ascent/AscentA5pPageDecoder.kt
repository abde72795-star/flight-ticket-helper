package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.Closeable

/**
 * The decode/retry portion of a5p.m264z().
 *
 * The caller supplies the shortest system display side because the original reads
 * Resources.getSystem().getDisplayMetrics() directly. The seam keeps the exact source
 * rule testable and avoids baking device metrics into pure image policy.
 */
internal object AscentA5pPageDecoder {

    data class DecodeAttempt(
        val sampleSize: Int,
        val widthAtSample: Int,
    )

    internal class DecodedPage(
        val bitmap: Bitmap,
        val sampleSize: Int,
        val attempts: List<DecodeAttempt>,
    ) : Closeable {
        override fun close() {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Source loop: while (width / sample) * (height / sample) > 20,000,000,
     * sample doubles. Android's integer division is retained.
     */
    fun initialSampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0)
        var sample = 1
        while ((width / sample).toLong() * (height / sample).toLong() > MAX_DECODE_PIXELS) {
            check(sample <= Int.MAX_VALUE / 2) { "Image dimensions exceed sample-size range" }
            sample *= 2
        }
        return sample
    }

    /**
     * Source retry gate for m264z(): double the sample only if width/(sample*2) remains
     * at least the shortest screen side. A missing display metric stops retries.
     */
    fun nextRetrySampleSize(
        width: Int,
        currentSampleSize: Int,
        shortestDisplaySide: Int,
    ): Int? {
        require(width > 0 && currentSampleSize > 0)
        if (shortestDisplaySide <= 0 || currentSampleSize > Int.MAX_VALUE / 2) return null
        val next = currentSampleSize * 2
        return next.takeIf { width / it >= shortestDisplaySide }
    }

    /**
     * Exact m264z decode attempts: at most three, starting at the 20M-pixel sample;
     * subsequent attempts use the source's screen-width guard.
     *
     * Only OutOfMemoryError is swallowed here, as in the original method.
     */
    fun decode(
        encodedImage: ByteArray,
        width: Int,
        height: Int,
        shortestDisplaySide: Int,
        onFailedAttempt: (DecodeAttempt) -> Unit = {},
    ): DecodedPage? {
        require(encodedImage.isNotEmpty())
        var sampleSize = initialSampleSize(width, height)
        val attempts = ArrayList<DecodeAttempt>(MAX_DECODE_ATTEMPTS)

        repeat(MAX_DECODE_ATTEMPTS) { attemptIndex ->
            if (attemptIndex > 0) {
                sampleSize = nextRetrySampleSize(
                    width = width,
                    currentSampleSize = sampleSize,
                    shortestDisplaySide = shortestDisplaySide,
                ) ?: return null
            }

            val attempt = DecodeAttempt(
                sampleSize = sampleSize,
                widthAtSample = width / sampleSize,
            )
            val bitmap = try {
                BitmapFactory.decodeByteArray(
                    encodedImage,
                    0,
                    encodedImage.size,
                    BitmapFactory.Options().apply { inSampleSize = sampleSize },
                )
            } catch (_: OutOfMemoryError) {
                null
            }

            if (bitmap != null) {
                attempts += attempt
                return DecodedPage(bitmap, sampleSize, attempts.toList())
            }

            attempts += attempt
            onFailedAttempt(attempt)
        }
        return null
    }

    const val MAX_DECODE_PIXELS = 20_000_000L
    const val MAX_DECODE_ATTEMPTS = 3
}
