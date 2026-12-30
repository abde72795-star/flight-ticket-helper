package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.Closeable

/**
 * Image dimension reader for a5p.m243n().
 *
 * PNG dimensions are read from IHDR, JPEG dimensions from SOF markers, and WebP dimensions
 * from the original nnj VP8/VP8L/VP8X parser. BitmapFactory is the source fallback path.
 */
internal object AscentImageDimensions {

    data class Dimensions(val width: Int, val height: Int) {
        init {
            require(width > 0 && height > 0)
        }
    }

    fun read(encodedImage: ByteArray): Dimensions? {
        if (encodedImage.size < MIN_HEADER_SIZE) return null
        return readPng(encodedImage)
            ?: readJpeg(encodedImage)
            ?: readWebp(encodedImage)
            ?: readAndroidBounds(encodedImage)
    }

    private fun readPng(bytes: ByteArray): Dimensions? {
        if (bytes.size < PNG_IHDR_END) return null
        val signature = byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4e,
            0x47,
            0x0d,
            0x0a,
            0x1a,
            0x0a,
        )
        if (!bytes.copyOfRange(0, signature.size).contentEquals(signature)) return null
        if (
            bytes[12] != 0x49.toByte() ||
            bytes[13] != 0x48.toByte() ||
            bytes[14] != 0x44.toByte() ||
            bytes[15] != 0x52.toByte()
        ) {
            return null
        }

        val width = readInt32BigEndian(bytes, 16)
        val height = readInt32BigEndian(bytes, 20)
        return dimensionsOrNull(width, height)
    }

    private fun readJpeg(bytes: ByteArray): Dimensions? {
        if (bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte()) return null
        var position = 2

        while (position < bytes.size) {
            while (position < bytes.size && (bytes[position].toInt() and 0xff) != 0xff) {
                position++
            }
            if (position >= bytes.size) return null

            while (position < bytes.size && (bytes[position].toInt() and 0xff) == 0xff) {
                position++
            }
            if (position >= bytes.size) return null

            val marker = bytes[position++].toInt() and 0xff
            if (marker == JPEG_EOI || marker == JPEG_SOS) return null
            if (marker == JPEG_SOI || marker == JPEG_TEM || marker in JPEG_RESTART_FIRST..JPEG_RESTART_LAST) {
                continue
            }
            if (position + 2 > bytes.size) return null

            val segmentLength = readUInt16BigEndian(bytes, position)
            if (segmentLength < 2 || position.toLong() + segmentLength > bytes.size.toLong()) {
                return null
            }

            if (marker in JPEG_SOF_MARKERS) {
                if (segmentLength < 7) return null
                val height = readUInt16BigEndian(bytes, position + 3)
                val width = readUInt16BigEndian(bytes, position + 5)
                return dimensionsOrNull(width, height)
            }

            position += segmentLength
        }
        return null
    }


    /**
     * Direct port of the WebP branch in a5p.m243n(), delegated there to nnj.e([B)[I.
     * The source recognizes the lossy VP8 frame header, lossless VP8L packed dimensions,
     * and extended VP8X 24-bit canvas dimensions.
     */
    private fun readWebp(bytes: ByteArray): Dimensions? {
        if (bytes.size < WEBP_MIN_SIZE) return null
        if (!matchesAscii(bytes, 0, "RIFF") || !matchesAscii(bytes, 8, "WEBP")) return null

        val width: Int
        val height: Int
        when {
            matchesAscii(bytes, WEBP_CHUNK_OFFSET, "VP8 ") -> {
                if (
                    unsigned(bytes[23]) != 0x9d ||
                    unsigned(bytes[24]) != 0x01 ||
                    unsigned(bytes[25]) != 0x2a
                ) {
                    return null
                }
                width = (unsigned(bytes[26]) or (unsigned(bytes[27]) shl 8)) and WEBP_DIMENSION_MASK
                height = (unsigned(bytes[28]) or (unsigned(bytes[29]) shl 8)) and WEBP_DIMENSION_MASK
            }

            matchesAscii(bytes, WEBP_CHUNK_OFFSET, "VP8L") -> {
                if (unsigned(bytes[20]) != 0x2f) return null
                val b21 = unsigned(bytes[21])
                val b22 = unsigned(bytes[22])
                val b23 = unsigned(bytes[23])
                val b24 = unsigned(bytes[24])
                // VP8L packs the width into the next byte and the low six bits of the following byte.
                // That byte's high two bits begin the height field.
                width = ((b21 shl 8) or (b22 and 0x3f)) + 1
                height = (((b24 and 0x0f) shl 10) or (b23 shl 2) or ((b22 and 0xc0) shr 6)) + 1
            }

            matchesAscii(bytes, WEBP_CHUNK_OFFSET, "VP8X") -> {
                width = readUInt24LittleEndian(bytes, 24) + 1
                height = readUInt24LittleEndian(bytes, 27) + 1
            }

            else -> return null
        }
        return dimensionsOrNull(width, height)
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, value: String): Boolean {
        if (offset < 0 || offset + value.length > bytes.size) return false
        for (index in value.indices) {
            if (unsigned(bytes[offset + index]) != value[index].code) return false
        }
        return true
    }

    private fun unsigned(value: Byte): Int = value.toInt() and 0xff

    private fun readUInt24LittleEndian(bytes: ByteArray, offset: Int): Int =
        unsigned(bytes[offset]) or
            (unsigned(bytes[offset + 1]) shl 8) or
            (unsigned(bytes[offset + 2]) shl 16)

    private fun readAndroidBounds(bytes: ByteArray): Dimensions? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            dimensionsOrNull(options.outWidth, options.outHeight)
        } catch (_: Throwable) {
            null
        }
    }

    private fun dimensionsOrNull(width: Int, height: Int): Dimensions? =
        if (width > 0 && height > 0) Dimensions(width, height) else null

    private fun readUInt16BigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun readInt32BigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)

    private const val MIN_HEADER_SIZE = 4
    private const val PNG_IHDR_END = 24
    private const val WEBP_MIN_SIZE = 30
    private const val WEBP_CHUNK_OFFSET = 12
    private const val WEBP_DIMENSION_MASK = 0x3fff
    private const val JPEG_EOI = 0xd9
    private const val JPEG_SOS = 0xda
    private const val JPEG_SOI = 0xd8
    private const val JPEG_TEM = 0x01
    private const val JPEG_RESTART_FIRST = 0xd0
    private const val JPEG_RESTART_LAST = 0xd7

    private val JPEG_SOF_MARKERS = setOf(
        0xc0,
        0xc1,
        0xc2,
        0xc3,
        0xc5,
        0xc6,
        0xc7,
        0xc9,
        0xca,
        0xcb,
        0xcd,
        0xce,
        0xcf,
    )
}

/**
 * a5p page geometry + p4p region decoder composition facade.
 *
 * It keeps the region decoder alive across slices so its full-image fallback is cached once.
 */
internal class AscentPageProcessor(
    private val encodedImage: ByteArray,
    private val pageKey: String,
    private val dimensionReader: (ByteArray) -> AscentImageDimensions.Dimensions? =
        AscentImageDimensions::read,
) : Closeable {

    data class PageLayout(
        val width: Int,
        val height: Int,
        val slices: List<AscentSliceGeometry.Slice>,
    )

    private val decoderDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AscentRegionDecoder(encodedImage)
    }
    private val decoder by decoderDelegate

    private val imageDimensions: AscentImageDimensions.Dimensions? by lazy {
        dimensionReader(encodedImage)
    }

    internal fun encodedImageForA5p(): ByteArray = encodedImage

    fun layout(): PageLayout? {
        val dimensions = imageDimensions ?: return null
        val count = AscentSliceGeometry.sliceCount(dimensions.width, dimensions.height)
        val slices = List(count) { index ->
            AscentSliceGeometry.slice(
                width = dimensions.width,
                height = dimensions.height,
                key = pageKey,
                index = index,
                count = count,
            )
        }
        return PageLayout(dimensions.width, dimensions.height, slices)
    }

    fun decodeSlice(slice: AscentSliceGeometry.Slice): Bitmap? {
        val dimensions = imageDimensions ?: return null
        if (slice.width != dimensions.width) return null
        if (slice.top < 0 || slice.bottom > dimensions.height || slice.bottom <= slice.top) {
            return null
        }
        return decoder.decode(
            top = slice.top,
            bottom = slice.bottom,
            width = slice.width,
        )
    }

    fun decodePreviewSlice(slice: AscentSliceGeometry.Slice, sampleSize: Int): Bitmap? {
        val dimensions = imageDimensions ?: return null
        if (slice.width != dimensions.width) return null
        if (slice.top < 0 || slice.bottom > dimensions.height || slice.bottom <= slice.top) return null
        return decoder.decodeSampledRegion(
            top = slice.top,
            bottom = slice.bottom,
            width = slice.width,
            sampleSize = sampleSize,
        )
    }

    fun drawSlice(
        destination: Bitmap,
        slice: AscentSliceGeometry.Slice,
        decodedSlice: Bitmap,
    ): Boolean {
        if (destination.isRecycled || decodedSlice.isRecycled) return false
        if (destination.width != slice.width || destination.height <= slice.bottom - 1) return false
        if (decodedSlice.width != slice.width || decodedSlice.height != slice.height) return false

        Canvas(destination).drawBitmap(decodedSlice, 0f, slice.top.toFloat(), null)
        return true
    }

    override fun close() {
        if (decoderDelegate.isInitialized()) decoder.close()
    }
}
