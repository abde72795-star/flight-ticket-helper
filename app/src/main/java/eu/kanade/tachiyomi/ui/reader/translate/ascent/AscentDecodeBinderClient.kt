package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import android.system.OsConstants
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * Synchronous client for AscentDecodeService's TX1/TX2/TX3 protocol.
 *
 * Call from an IO dispatcher: Bitmap decoding and Binder transactions are synchronous.
 * The owner is responsible for binding the local service and closing/unbinding separately.
 */
internal class AscentDecodeBinderClient(
    private val binder: IBinder,
) {

    data class StoreReply(
        val status: Int,
        val id: Long? = null,
        val width: Int? = null,
        val height: Int? = null,
    )

    data class DecodeReply(
        val status: Int,
        val bitmap: Bitmap? = null,
    )

    fun storeImage(encodedImage: ByteArray): StoreReply {
        requireSharedMemorySupport()
        if (encodedImage.isEmpty() || encodedImage.size > AscentDecodeImageStore.MAX_INPUT_BYTES) {
            return StoreReply(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
        }

        val shared = try {
            SharedMemory.create("rm_decode_in", encodedImage.size)
        } catch (_: Throwable) {
            return StoreReply(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
        }

        return try {
            val mapped = shared.mapReadWrite()
            try {
                mapped.put(encodedImage)
            } finally {
                SharedMemory.unmap(mapped)
            }

            if (!shared.setProtect(OsConstants.PROT_READ)) {
                return StoreReply(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
            }

            transact(AscentDecodeService.TX_STORE_IMAGE) { data ->
                data.writeInt(encodedImage.size)
                shared.writeToParcel(data, 0)
            }.useRecycled { reply ->
                val status = reply.readInt()
                if (status != AscentDecodeImageStore.Status.SUCCESS.wireCode) {
                    StoreReply(status)
                } else {
                    StoreReply(
                        status = status,
                        id = reply.readLong(),
                        width = reply.readInt(),
                        height = reply.readInt(),
                    )
                }
            }
        } catch (_: Throwable) {
            StoreReply(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
        } finally {
            try {
                shared.close()
            } catch (_: Throwable) {
                // Close the input descriptor even when the transaction fails.
            }
        }
    }

    fun decodeImage(
        id: Long,
        sampleSize: Int = 1,
        region: Rect? = null,
    ): DecodeReply {
        requireSharedMemorySupport()
        return try {
            transact(AscentDecodeService.TX_DECODE_IMAGE) { data ->
                data.writeLong(id)
                data.writeInt(sampleSize)
                data.writeInt(if (region == null) 0 else 1)
                val rect = region ?: Rect()
                data.writeInt(rect.left)
                data.writeInt(rect.top)
                data.writeInt(rect.right)
                data.writeInt(rect.bottom)
            }.useRecycled { reply ->
                val status = reply.readInt()
                if (status != AscentDecodeImageStore.Status.SUCCESS.wireCode) {
                    DecodeReply(status)
                } else {
                    val width = reply.readInt()
                    val height = reply.readInt()
                    val shared = SharedMemory.CREATOR.createFromParcel(reply)
                    try {
                        val expectedBytes = width.toLong() * height.toLong() * BYTES_PER_PIXEL
                        if (
                            width <= 0 ||
                            height <= 0 ||
                            expectedBytes <= 0 ||
                            expectedBytes > Int.MAX_VALUE ||
                            shared.size < expectedBytes.toInt()
                        ) {
                            DecodeReply(
                                AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode,
                            )
                        } else {
                            val pixels = ByteArray(expectedBytes.toInt())
                            val mapped = shared.mapReadOnly()
                            try {
                                if (mapped.remaining() < pixels.size) {
                                    DecodeReply(
                                        AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode,
                                    )
                                } else {
                                    mapped.get(pixels)
                                    val bitmap = Bitmap.createBitmap(
                                        width,
                                        height,
                                        Bitmap.Config.ARGB_8888,
                                    )
                                    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
                                    DecodeReply(status, bitmap)
                                }
                            } finally {
                                SharedMemory.unmap(mapped)
                            }
                        }
                    } finally {
                        shared.close()
                    }
                }
            }
        } catch (_: Throwable) {
            DecodeReply(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
        }
    }

    fun releaseImage(id: Long): Int {
        return try {
            transact(AscentDecodeService.TX_RELEASE_IMAGE) { data ->
                data.writeLong(id)
            }.useRecycled { reply -> reply.readInt() }
        } catch (_: Throwable) {
            AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode
        }
    }

    private fun transact(
        code: Int,
        writeData: (Parcel) -> Unit,
    ): Parcel {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            writeData(data)
            data.setDataPosition(0)
            if (!binder.transact(code, data, reply, 0)) {
                throw IllegalStateException("DecodeService did not handle transaction $code")
            }
            reply.setDataPosition(0)
            return reply
        } catch (error: Throwable) {
            reply.recycle()
            throw error
        } finally {
            data.recycle()
        }
    }

    private inline fun <T> Parcel.useRecycled(block: (Parcel) -> T): T {
        return try {
            block(this)
        } finally {
            recycle()
        }
    }

    private fun requireSharedMemorySupport() {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            "Ascent DecodeService requires Android 8.1 (API 27) or newer"
        }
    }

    private companion object {
        const val BYTES_PER_PIXEL = 4L
    }
}
