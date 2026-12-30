package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.Log
import java.io.Closeable

/**
 * Faithful Kotlin port of Ascent's p4p region decoder.
 *
 * Source: abde72795-star/dex, branch ascent-diagnostic-experiment,
 * diagnostic-output/reader-source/smali_classes4/p4p.smali
 *
 * Keeps the original three-stage behavior:
 * 1. Decode the requested rectangle with BitmapRegionDecoder.
 * 2. Correct a vertically shifted region when its dimensions allow it.
 * 3. Fall back to one cached full-page decode when region decoding fails.
 *
 * Decode and close are serialized to prevent recycling a bitmap while it is in use.
 */
internal class AscentRegionDecoder(
    private val encodedImage: ByteArray,
) : Closeable {

    private val lock = Any()
    private val imageDimensions by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AscentImageDimensions.read(encodedImage)
    }

    private val regionDecoder: BitmapRegionDecoder? = try {
        BitmapRegionDecoder.newInstance(encodedImage, 0, encodedImage.size, false)
    } catch (_: Throwable) {
        null
    }

    private var fullBitmap: Bitmap? = null
    private var hasLoggedOffsetCorrection = false

    /**
     * Decodes [top] (inclusive) until [bottom] (exclusive), returning [width] pixels.
     * Returns null when neither region nor full-image decoding can supply the request.
     */
    fun decode(top: Int, bottom: Int, width: Int): Bitmap? = synchronized(lock) {
        val dimensions = imageDimensions ?: return@synchronized null
        if (top < 0 || bottom <= top || bottom > dimensions.height || width <= 0 || width > dimensions.width) {
            return@synchronized null
        }
        val expectedHeight = bottom - top
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        var region: Bitmap? = try {
            regionDecoder?.decodeRegion(Rect(0, top, width, bottom), options)
        } catch (_: Throwable) {
            null
        }

        if (region != null && (region.width != width || region.height != expectedHeight)) {
            val offset = region.height - expectedHeight
            val validOffset = offset >= 0 && offset <= top

            if (!validOffset || region.width < width) {
                Log.w(
                    LOG_TAG,
                    "rows $top..$bottom came back ${region.width}x${region.height}: cut from the whole page",
                )
                region.recycle()
                region = null
            } else {
                if (!hasLoggedOffsetCorrection) {
                    hasLoggedOffsetCorrection = true
                    Log.i(
                        LOG_TAG,
                        "rows $top..$bottom came back from row ${top - offset}: cut to the rows asked for",
                    )
                }

                val corrected = try {
                    Bitmap.createBitmap(region, 0, offset, width, expectedHeight)
                } catch (_: OutOfMemoryError) {
                    null
                }

                if (corrected !== region) {
                    region.recycle()
                }
                region = corrected
            }
        }

        if (region != null) return@synchronized region

        val source = fullBitmap ?: run {
            val decoded = try {
                BitmapFactory.decodeByteArray(encodedImage, 0, encodedImage.size)
            } catch (_: Throwable) {
                null
            } ?: return@synchronized null

            fullBitmap = decoded
            decoded
        }

        if (bottom > source.height || width > source.width) {
            return@synchronized null
        }

        try {
            Bitmap.createBitmap(source, 0, top, width, expectedHeight)
        } catch (_: Throwable) {
            null
        }
    }


    /**
     * The a5p background-preview path calls BitmapRegionDecoder.decodeRegion directly with
     * inSampleSize=32. Unlike [decode], this helper intentionally does not apply offset
     * correction or full-bitmap fallback; the caller performs the source p4p.f fallback.
     */
    fun decodeSampledRegion(
        top: Int,
        bottom: Int,
        width: Int,
        sampleSize: Int,
    ): Bitmap? = synchronized(lock) {
        if (sampleSize <= 0 || top < 0 || bottom <= top || width <= 0) {
            return@synchronized null
        }
        try {
            regionDecoder?.decodeRegion(
                Rect(0, top, width, bottom),
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                },
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun close() {
        synchronized(lock) {
            try {
                regionDecoder?.recycle()
            } catch (_: Throwable) {
                // Match the source's best-effort release of BitmapRegionDecoder.
            }

            fullBitmap?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            fullBitmap = null
        }
    }

    private companion object {
        const val LOG_TAG = "PageTranslator"
    }
}
