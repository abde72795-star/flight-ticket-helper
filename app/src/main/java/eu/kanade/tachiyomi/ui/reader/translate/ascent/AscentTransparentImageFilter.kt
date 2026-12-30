package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap

/**
 * Source-backed port of h1n.b([B) and h1n.a(Bitmap).
 *
 * A5P skips OCR only when the encoded format can carry transparency and the decoded bitmap
 * actually contains enough non-opaque pixels. The byte-format probe is intentionally
 * conservative for unknown formats, matching the source's true default.
 */
internal object AscentTransparentImageFilter {

    fun shouldSkip(encodedImage: ByteArray, bitmap: Bitmap): Boolean =
        encodedFormatMayCarryTransparency(encodedImage) && hasSignificantAlpha(bitmap)

    /** h1n.b([B): inspect PNG transparency metadata and the WebP alpha flags. */
    fun encodedFormatMayCarryTransparency(bytes: ByteArray): Boolean {
        if (bytes.size < MIN_FORMAT_HEADER_BYTES) return false

        if (
            unsigned(bytes[0]) == JPEG_MARKER_PREFIX &&
            unsigned(bytes[1]) == JPEG_SOI
        ) {
            return false
        }

        if (unsigned(bytes[0]) == PNG_SIGNATURE_PREFIX && matchesAscii(bytes, 1, "PNG")) {
            if (bytes.size < PNG_MIN_IHDR_BYTES || !matchesAscii(bytes, PNG_IHDR_TYPE_OFFSET, "IHDR")) {
                return true
            }

            val colorType = unsigned(bytes[PNG_COLOR_TYPE_OFFSET])
            if (colorType == PNG_COLOR_TYPE_GRAY_ALPHA || colorType == PNG_COLOR_TYPE_RGBA) {
                return true
            }

            var offset = PNG_FIRST_CHUNK_OFFSET
            while (offset.toLong() + PNG_CHUNK_HEADER_SIZE <= bytes.size.toLong()) {
                val chunkLength = readUInt32BigEndian(bytes, offset)
                val chunkTypeOffset = offset + PNG_CHUNK_LENGTH_BYTES
                val chunkType = ascii(bytes, chunkTypeOffset, PNG_CHUNK_TYPE_BYTES) ?: return true

                if (chunkType == "tRNS") return true
                if (chunkType == "IDAT" || chunkType == "IEND") return false

                val nextOffset = offset.toLong() + PNG_CHUNK_OVERHEAD + chunkLength
                if (nextOffset < 0L || nextOffset > bytes.size.toLong()) return true
                offset = nextOffset.toInt()
            }
            return true
        }

        if (matchesAscii(bytes, 0, "RIFF") && matchesAscii(bytes, WEBP_SIGNATURE_OFFSET, "WEBP")) {
            return when {
                matchesAscii(bytes, WEBP_CHUNK_OFFSET, "VP8 ") -> false
                matchesAscii(bytes, WEBP_CHUNK_OFFSET, "VP8L") -> {
                    if (bytes.size <= WEBP_LOSSLESS_FLAGS_OFFSET) {
                        false
                    } else {
                        (unsigned(bytes[WEBP_LOSSLESS_FLAGS_OFFSET]) and WEBP_LOSSLESS_ALPHA_FLAG) != 0
                    }
                }
                matchesAscii(bytes, WEBP_CHUNK_OFFSET, "VP8X") -> {
                    if (bytes.size <= WEBP_EXTENDED_FLAGS_OFFSET) {
                        false
                    } else {
                        (unsigned(bytes[WEBP_EXTENDED_FLAGS_OFFSET]) and WEBP_EXTENDED_ALPHA_FLAG) != 0
                    }
                }
                else -> true
            }
        }

        // h1n.b returns true for an unrecognized non-JPEG format and lets bitmap alpha sampling
        // make the final decision.
        return true
    }

    /** h1n.a(Bitmap): sample every fourth pixel in each fourth row. */
    fun hasSignificantAlpha(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false

        val row = IntArray(width)
        var transparentSamples = 0L
        var totalSamples = 0L
        return try {
            var y = 0
            while (y < height) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                var x = 0
                while (x < width) {
                    if ((row[x] ushr 24) < ALPHA_OPAQUE_THRESHOLD) {
                        transparentSamples++
                    }
                    totalSamples++
                    x += PIXEL_SAMPLE_STEP
                }
                y += ROW_SAMPLE_STEP
            }

            transparentSamples >= MIN_TRANSPARENT_SAMPLES &&
                transparentSamples * TRANSPARENCY_RATIO_DENOMINATOR >=
                totalSamples * TRANSPARENCY_RATIO_NUMERATOR
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, value: String): Boolean =
        ascii(bytes, offset, value.length) == value

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String? {
        if (offset < 0 || length < 0 || offset.toLong() + length > bytes.size.toLong()) return null
        return buildString(length) {
            for (index in 0 until length) append(unsigned(bytes[offset + index]).toChar())
        }
    }

    private fun unsigned(value: Byte): Int = value.toInt() and 0xff

    private fun readUInt32BigEndian(bytes: ByteArray, offset: Int): Long =
        (unsigned(bytes[offset]).toLong() shl 24) or
            (unsigned(bytes[offset + 1]).toLong() shl 16) or
            (unsigned(bytes[offset + 2]).toLong() shl 8) or
            unsigned(bytes[offset + 3]).toLong()

    private const val MIN_FORMAT_HEADER_BYTES = 16
    private const val JPEG_MARKER_PREFIX = 0xff
    private const val JPEG_SOI = 0xd8
    private const val PNG_SIGNATURE_PREFIX = 0x89
    private const val PNG_MIN_IHDR_BYTES = 26
    private const val PNG_IHDR_TYPE_OFFSET = 12
    private const val PNG_COLOR_TYPE_OFFSET = 25
    private const val PNG_COLOR_TYPE_GRAY_ALPHA = 4
    private const val PNG_COLOR_TYPE_RGBA = 6
    private const val PNG_FIRST_CHUNK_OFFSET = 8
    private const val PNG_CHUNK_LENGTH_BYTES = 4
    private const val PNG_CHUNK_TYPE_BYTES = 4
    private const val PNG_CHUNK_HEADER_SIZE = 8L
    private const val PNG_CHUNK_OVERHEAD = 12L
    private const val WEBP_SIGNATURE_OFFSET = 8
    private const val WEBP_CHUNK_OFFSET = 12
    private const val WEBP_LOSSLESS_FLAGS_OFFSET = 24
    private const val WEBP_EXTENDED_FLAGS_OFFSET = 20
    private const val WEBP_LOSSLESS_ALPHA_FLAG = 0x10
    private const val WEBP_EXTENDED_ALPHA_FLAG = 0x10
    private const val ALPHA_OPAQUE_THRESHOLD = 250
    private const val PIXEL_SAMPLE_STEP = 4
    private const val ROW_SAMPLE_STEP = 4
    private const val MIN_TRANSPARENT_SAMPLES = 8L
    private const val TRANSPARENCY_RATIO_NUMERATOR = 10L
    private const val TRANSPARENCY_RATIO_DENOMINATOR = 1000L
}
