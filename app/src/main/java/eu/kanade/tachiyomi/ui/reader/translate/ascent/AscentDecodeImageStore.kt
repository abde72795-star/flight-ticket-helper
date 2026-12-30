package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.Build
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom

/**
 * Kotlin port of DecodeService's encoded-image registry and decode operations.
 *
 * It is deliberately independent from p4p: DecodeService has its own 8-entry / 96 MiB
 * LRU, its own lazy BitmapRegionDecoder per image and its own 16-million-pixel output gate.
 * SharedMemory/Binder marshaling is layered around this core in the service adapter.
 */
internal class AscentDecodeImageStore(
    private val imageInspector: (ByteArray) -> ImageDimensions? = ::readImageDimensions,
    private val idGenerator: () -> Long = { SECURE_RANDOM.nextLong() },
) : Closeable {

    data class ImageDimensions(val width: Int, val height: Int)

    data class StoredImage(
        val id: Long,
        val width: Int,
        val height: Int,
        val encodedBytes: Int,
    )

    enum class Status(val wireCode: Int) {
        SUCCESS(0),
        DECODE_FAILED(1),
        IMAGE_NOT_FOUND_OR_DECODER_CLOSED(2),
        INVALID_REGION_OR_DECODER(3),
        INVALID_OUTPUT_OR_MEMORY(4),
    }

    sealed interface InsertResult {
        data class Stored(val image: StoredImage) : InsertResult
        data class Rejected(val status: Status) : InsertResult
    }

    sealed interface DecodeResult {
        data class Success(val bitmap: Bitmap) : DecodeResult
        data class Failure(val status: Status) : DecodeResult
    }

    private class Record(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
    ) {
        val lock = Any()
        var regionDecoder: BitmapRegionDecoder? = null
        var regionDecoderAttempted = false
        var closed = false

        fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                try {
                    regionDecoder?.recycle()
                } catch (_: Throwable) {
                    // The service releases every image even if a decoder is already invalid.
                }
                regionDecoder = null
            }
        }
    }

    private val lock = Any()
    private val images = LinkedHashMap<Long, Record>(16, 0.75f, true)
    private var encodedBytesTotal = 0L
    private var closed = false

    fun insert(sharedMemoryBytes: ByteArray, declaredSize: Int = sharedMemoryBytes.size): InsertResult {
        if (declaredSize !in 1..MAX_INPUT_BYTES || declaredSize > sharedMemoryBytes.size) {
            return InsertResult.Rejected(Status.INVALID_OUTPUT_OR_MEMORY)
        }

        val encoded = sharedMemoryBytes.copyOf(declaredSize)
        val dimensions = try {
            imageInspector(encoded)
        } catch (_: Throwable) {
            null
        } ?: return InsertResult.Rejected(Status.DECODE_FAILED)

        if (dimensions.width <= 0 || dimensions.height <= 0) {
            return InsertResult.Rejected(Status.DECODE_FAILED)
        }

        val record = Record(encoded, dimensions.width, dimensions.height)
        val evicted = ArrayList<Record>()
        val id: Long

        synchronized(lock) {
            if (closed) {
                return InsertResult.Rejected(Status.INVALID_OUTPUT_OR_MEMORY)
            }

            var candidate: Long
            do {
                candidate = idGenerator()
            } while (candidate == 0L || images.containsKey(candidate))

            id = candidate
            images[id] = record
            encodedBytesTotal += encoded.size.toLong()

            val iterator = images.entries.iterator()
            while (
                (images.size > MAX_ENTRIES || encodedBytesTotal > MAX_TOTAL_BYTES) &&
                iterator.hasNext()
            ) {
                val eldest = iterator.next()
                if (eldest.key == id) continue

                encodedBytesTotal -= eldest.value.bytes.size.toLong()
                evicted += eldest.value
                iterator.remove()
            }
        }

        evicted.forEach(Record::close)
        return InsertResult.Stored(
            StoredImage(
                id = id,
                width = dimensions.width,
                height = dimensions.height,
                encodedBytes = encoded.size,
            ),
        )
    }

    /**
     * Mirrors DecodeService TX2. Sample size is clamped to [1, 1024].
     * A null region means decode the complete image.
     */
    fun decode(
        id: Long,
        sampleSize: Int,
        region: Rect? = null,
    ): DecodeResult {
        val record = synchronized(lock) {
            if (closed) null else images[id]
        } ?: return DecodeResult.Failure(Status.IMAGE_NOT_FOUND_OR_DECODER_CLOSED)

        return synchronized(record.lock) {
            if (record.closed) {
                return@synchronized DecodeResult.Failure(
                    Status.IMAGE_NOT_FOUND_OR_DECODER_CLOSED,
                )
            }

            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceIn(1, MAX_SAMPLE_SIZE)
                inPreferredConfig = Bitmap.Config.ARGB_8888
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
                }
            }

            val decoded = if (region == null) {
                try {
                    BitmapFactory.decodeByteArray(record.bytes, 0, record.bytes.size, options)
                } catch (_: OutOfMemoryError) {
                    return@synchronized DecodeResult.Failure(Status.INVALID_OUTPUT_OR_MEMORY)
                } catch (_: RuntimeException) {
                    null
                }
            } else {
                val clipped = Rect(region)
                if (!clipped.intersect(Rect(0, 0, record.width, record.height)) || clipped.isEmpty) {
                    return@synchronized DecodeResult.Failure(Status.INVALID_REGION_OR_DECODER)
                }

                when (val result = decodeRegion(record, clipped, options)) {
                    is RegionResult.Decoded -> result.bitmap
                    is RegionResult.Failed -> {
                        return@synchronized DecodeResult.Failure(result.status)
                    }
                }
            } ?: return@synchronized DecodeResult.Failure(Status.DECODE_FAILED)

            val output = if (decoded.config == Bitmap.Config.ARGB_8888) {
                decoded
            } else {
                val converted = try {
                    decoded.copy(Bitmap.Config.ARGB_8888, false)
                } catch (_: OutOfMemoryError) {
                    null
                }
                decoded.recycle()
                converted
            } ?: return@synchronized DecodeResult.Failure(Status.INVALID_OUTPUT_OR_MEMORY)

            val pixels = output.width.toLong() * output.height.toLong()
            if (pixels > MAX_OUTPUT_PIXELS || output.byteCount <= 0) {
                output.recycle()
                return@synchronized DecodeResult.Failure(Status.INVALID_OUTPUT_OR_MEMORY)
            }

            DecodeResult.Success(output)
        }
    }

    private fun decodeRegion(
        record: Record,
        clippedRegion: Rect,
        options: BitmapFactory.Options,
    ): RegionResult {
        if (!record.regionDecoderAttempted) {
            record.regionDecoderAttempted = true
            record.regionDecoder = try {
                BitmapRegionDecoder.newInstance(record.bytes, 0, record.bytes.size, false)
            } catch (_: IOException) {
                null
            }
        }

        val decoder = record.regionDecoder
            ?: return RegionResult.Failed(Status.INVALID_REGION_OR_DECODER)
        return try {
            decoder.decodeRegion(clippedRegion, options)
                ?.let(RegionResult::Decoded)
                ?: RegionResult.Failed(Status.DECODE_FAILED)
        } catch (_: IllegalStateException) {
            RegionResult.Failed(Status.IMAGE_NOT_FOUND_OR_DECODER_CLOSED)
        } catch (_: IllegalArgumentException) {
            RegionResult.Failed(Status.DECODE_FAILED)
        }
    }

    private sealed interface RegionResult {
        data class Decoded(val bitmap: Bitmap) : RegionResult
        data class Failed(val status: Status) : RegionResult
    }

    fun release(id: Long): Boolean {
        val removed = synchronized(lock) {
            val record = images.remove(id) ?: return@synchronized null
            encodedBytesTotal -= record.bytes.size.toLong()
            record
        } ?: return false

        removed.close()
        return true
    }

    fun contains(id: Long): Boolean = synchronized(lock) { images.containsKey(id) }

    fun entryCount(): Int = synchronized(lock) { images.size }

    fun totalEncodedBytes(): Long = synchronized(lock) { encodedBytesTotal }

    override fun close() {
        val remaining = synchronized(lock) {
            if (closed) return
            closed = true
            val copy = images.values.toList()
            images.clear()
            encodedBytesTotal = 0L
            copy
        }
        remaining.forEach(Record::close)
    }

    companion object {
        const val MAX_INPUT_BYTES = 0x2000000
        const val MAX_ENTRIES = 8
        const val MAX_TOTAL_BYTES = 0x6000000L
        const val MAX_OUTPUT_PIXELS = 0xF42400L
        const val MAX_SAMPLE_SIZE = 1024

        private val SECURE_RANDOM = SecureRandom()

        private fun readImageDimensions(bytes: ByteArray): ImageDimensions? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            return if (options.outWidth > 0 && options.outHeight > 0) {
                ImageDimensions(options.outWidth, options.outHeight)
            } else {
                null
            }
        }
    }
}
