package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.Closeable

/**
 * Kotlin port of Ascent p4p.
 *
 * It keeps the encoded source bytes and a BitmapRegionDecoder. A requested
 * full-width vertical range is decoded directly from the encoded image. If
 * the platform decoder returns a shifted/oversized range, Ascent's recovery
 * rule is applied: cut the requested height from the returned bitmap only
 * when the excess rows can be explained by an offset above the requested top.
 *
 * If region decoding is unavailable or inconsistent, p4p lazily decodes and
 * retains one full source bitmap, then copies the requested region from it.
 */
internal class AscentRegionBitmapSource(
    private val encodedBytes: ByteArray,
) : Closeable {

    private val lock = Any()
    private val decoder: BitmapRegionDecoder?
    private val sourceWidth: Int
    private val sourceHeight: Int
    private var fallbackBitmap: Bitmap? = null
    private var closed = false

    init {
        require(encodedBytes.isNotEmpty()) { "Image data is empty" }

        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(
            encodedBytes,
            0,
            encodedBytes.size,
            bounds,
        )
        sourceWidth = bounds.outWidth
        sourceHeight = bounds.outHeight

        decoder = try {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(
                encodedBytes,
                0,
                encodedBytes.size,
                false,
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * True only when source-byte coordinates equal the current page bitmap's
     * coordinates. This prevents mixing full-resolution decoder coordinates
     * with a downsampled page bitmap.
     */
    fun matches(width: Int, height: Int): Boolean =
        sourceWidth == width && sourceHeight == height

    /**
     * Decode [top, bottom) across the complete [requestedWidth].
     * The caller owns and must recycle the returned Bitmap.
     */
    fun decode(
        top: Int,
        bottom: Int,
        requestedWidth: Int,
    ): Bitmap? = synchronized(lock) {
        if (closed || top < 0 || bottom <= top || requestedWidth <= 0) return@synchronized null
        if (bottom > sourceHeight || requestedWidth > sourceWidth) return@synchronized null

        val requestedHeight = bottom - top
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        var region = try {
            decoder?.decodeRegion(
                Rect(0, top, requestedWidth, bottom),
                options,
            )
        } catch (_: Throwable) {
            null
        }

        if (region != null) {
            if (
                region.width != requestedWidth ||
                region.height != requestedHeight
            ) {
                val excessTop = region.height - requestedHeight
                if (
                    excessTop < 0 ||
                    excessTop > top ||
                    region.width < requestedWidth
                ) {
                    region.recycle()
                    region = null
                } else {
                    val cropped = try {
                        Bitmap.createBitmap(
                            region,
                            0,
                            excessTop,
                            requestedWidth,
                            requestedHeight,
                        )
                    } catch (_: OutOfMemoryError) {
                        null
                    } catch (_: RuntimeException) {
                        null
                    }
                    if (cropped !== region) region.recycle()
                    region = cropped
                }
            }
            if (region != null) return@synchronized region
        }

        val full = fallbackBitmap ?: try {
            BitmapFactory.decodeByteArray(
                encodedBytes,
                0,
                encodedBytes.size,
            )?.also { fallbackBitmap = it }
        } catch (_: Throwable) {
            null
        } ?: return@synchronized null

        if (bottom > full.height || requestedWidth > full.width) {
            return@synchronized null
        }

        try {
            Bitmap.createBitmap(
                full,
                0,
                top,
                requestedWidth,
                requestedHeight,
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true

            runCatching { decoder?.recycle() }
            fallbackBitmap?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            fallbackBitmap = null
        }
    }
}
