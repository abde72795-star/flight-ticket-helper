package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.Closeable

/** Reads areas of a page from its encoded bytes, without ever holding the full-resolution bitmap. */
internal class RegionPageDecoder private constructor(private val decoder: BitmapRegionDecoder) : Closeable {
    private val decoderLock = Any()

    val width: Int = decoder.width
    val height: Int = decoder.height

    fun decodeRegion(requested: Rect, sampleSize: Int = 1): Bitmap {
        require(sampleSize >= 1) { "sampleSize must be at least 1" }
        val area = Rect(requested)
        require(area.intersect(0, 0, width, height)) { "Requested image region is outside page bounds" }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        return synchronized(decoderLock) {
            check(!decoder.isRecycled) { "Region decoder is already recycled" }
            decoder.decodeRegion(area, options)
                ?: throw PageTranslationException("Could not decode requested page region")
        }
    }

    override fun close() {
        synchronized(decoderLock) {
            if (!decoder.isRecycled) decoder.recycle()
        }
    }

    companion object {
        /** Null when the format has no region decoding; the caller then decodes the whole page. */
        @Suppress("DEPRECATION")
        fun open(bytes: ByteArray): RegionPageDecoder? = runCatching {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)?.let(::RegionPageDecoder)
        }.getOrNull()
    }
}
// KMK <--
