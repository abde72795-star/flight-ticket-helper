package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Ascent's page region decoder (p4p). Rows are decoded with a region decoder; a decoder that answers with rows
 * above the ones asked for is cut to them, and one that fails or answers wrongly is replaced by a decode of the
 * whole page, kept until [close].
 */
internal class AscentRegionDecoder(private val bytes: ByteArray) : AutoCloseable {
    @Suppress("DEPRECATION")
    private val decoder = runCatching { BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false) }.getOrNull()
    private var whole: Bitmap? = null
    private var said = false

    /** Rows [top] until [bottom] of the left [width] pixels, or null when the page cannot give them. */
    fun rows(top: Int, bottom: Int, width: Int): Bitmap? =
        fromDecoder(top, bottom, width) ?: fromWhole(top, bottom, width)

    private fun fromDecoder(top: Int, bottom: Int, width: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bitmap = runCatching { decoder?.decodeRegion(Rect(0, top, width, bottom), options) }.getOrNull()
            ?: return null
        val height = bottom - top
        if (bitmap.width == width && bitmap.height == height) return bitmap
        val extra = bitmap.height - height
        if (extra < 0 || extra > top || bitmap.width < width) {
            logcat(LogPriority.WARN) {
                "rows $top..$bottom came back ${bitmap.width}x${bitmap.height}: cut from the whole page"
            }
            bitmap.recycle()
            return null
        }
        if (!said) {
            said = true
            logcat(LogPriority.INFO) {
                "rows $top..$bottom came back from row ${top - extra}: cut to the rows asked for"
            }
        }
        val cut = try {
            Bitmap.createBitmap(bitmap, 0, extra, width, height)
        } catch (_: OutOfMemoryError) {
            null
        }
        if (cut !== bitmap) bitmap.recycle()
        return cut
    }

    private fun fromWhole(top: Int, bottom: Int, width: Int): Bitmap? {
        val page = whole
            ?: runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()?.also { whole = it }
            ?: return null
        if (bottom > page.height || width > page.width) return null
        return runCatching { Bitmap.createBitmap(page, 0, top, width, bottom - top) }.getOrNull()
    }

    override fun close() {
        runCatching { decoder?.recycle() }
        whole?.recycle()
        whole = null
    }
}
