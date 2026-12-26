package eu.kanade.tachiyomi.ui.reader.translate

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlin.math.min

/**
 * Kotlin port of Ascent a5p.m264z().
 *
 * Ascent first limits a decoded page to 20,000,000 pixels using a power-of-two
 * inSampleSize. If allocation fails, it makes at most two further attempts,
 * doubling the sample size only while the decoded width would remain at least
 * the smaller physical display dimension.
 *
 * Shinpo needs a mutable ARGB bitmap for its page restoration/drawing adapter;
 * that mutability is the host-side compatibility requirement, not a change to
 * Ascent's sampling policy.
 */
internal object AscentPageBitmapDecoder {
    private const val TAG = "PageTranslator"
    private const val MAX_DECODED_PIXELS = 20_000_000L
    private const val MAX_ATTEMPTS = 3

    fun decode(bytes: ByteArray): Bitmap {
        if (bytes.isEmpty()) {
            throw PageTranslationException("Image data is empty")
        }

        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

        val sourceWidth = bounds.outWidth
        val sourceHeight = bounds.outHeight
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            throw PageTranslationException("Unsupported image format")
        }

        var sampleSize = 1
        while (
            (sourceWidth.toLong() / sampleSize) *
                (sourceHeight.toLong() / sampleSize) > MAX_DECODED_PIXELS
        ) {
            sampleSize *= 2
        }

        val minimumDisplaySide = runCatching {
            val metrics = Resources.getSystem().displayMetrics
            min(metrics.widthPixels, metrics.heightPixels)
        }.getOrDefault(0)

        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            if (attempt > 0) {
                val nextSample = sampleSize * 2
                if (
                    minimumDisplaySide <= 0 ||
                    nextSample <= 0 ||
                    sourceWidth / nextSample < minimumDisplaySide
                ) {
                    break
                }
                sampleSize = nextSample
            }

            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val decoded = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: OutOfMemoryError) {
                null
            } catch (error: RuntimeException) {
                Log.w(TAG, "Page decode failed at 1/$sampleSize", error)
                null
            }

            if (decoded != null) return decoded

            Log.w(
                TAG,
                "Page of ${sourceWidth}x${sourceHeight} not decoded at 1/$sampleSize",
            )
            attempt++
        }

        throw PageTranslationException(
            "Could not decode the image within Ascent's page pixel budget",
        )
    }
}
