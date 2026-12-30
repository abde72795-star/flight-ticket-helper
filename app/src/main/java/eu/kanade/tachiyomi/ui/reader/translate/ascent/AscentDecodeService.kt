package eu.kanade.tachiyomi.ui.reader.translate.ascent

import android.app.Service
import android.graphics.Rect
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import android.system.OsConstants
import java.nio.ByteBuffer

/**
 * Local Binder host for the original Ascent DecodeService transaction contract.
 *
 * TX1 stores encoded image bytes and returns id/width/height.
 * TX2 decodes a full image or region and returns pixel bytes through SharedMemory.
 * TX3 releases the stored image id.
 */
internal class AscentDecodeService : Service() {

    private lateinit var imageStore: AscentDecodeImageStore

    private val binder = object : Binder() {
        override fun onTransact(
            code: Int,
            data: Parcel,
            reply: Parcel?,
            flags: Int,
        ): Boolean {
            if (reply == null) return super.onTransact(code, data, reply, flags)

            return try {
                when (code) {
                    TX_STORE_IMAGE -> storeImage(data, reply)
                    TX_DECODE_IMAGE -> decodeImage(data, reply)
                    TX_RELEASE_IMAGE -> releaseImage(data, reply)
                    else -> return super.onTransact(code, data, reply, flags)
                }
                true
            } catch (_: OutOfMemoryError) {
                reply.setDataPosition(0)
                reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
                true
            } catch (_: RuntimeException) {
                reply.setDataPosition(0)
                reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
                true
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        imageStore = AscentDecodeImageStore()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        if (::imageStore.isInitialized) imageStore.close()
        super.onDestroy()
    }

    private fun storeImage(data: Parcel, reply: Parcel) {
        val declaredSize = data.readInt()
        val shared = try {
            SharedMemory.CREATOR.createFromParcel(data)
        } catch (_: RuntimeException) {
            null
        }

        if (shared == null) {
            reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
            return
        }

        try {
            if (
                declaredSize !in 1..AscentDecodeImageStore.MAX_INPUT_BYTES ||
                shared.size < declaredSize
            ) {
                reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
                return
            }

            val bytes = ByteArray(declaredSize)
            val mapped = shared.mapReadOnly()
            try {
                if (mapped.remaining() < declaredSize) {
                    reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
                    return
                }
                mapped.get(bytes)
            } finally {
                SharedMemory.unmap(mapped)
            }

            when (val stored = imageStore.insert(bytes, declaredSize)) {
                is AscentDecodeImageStore.InsertResult.Rejected -> {
                    reply.writeInt(stored.status.wireCode)
                }
                is AscentDecodeImageStore.InsertResult.Stored -> {
                    reply.writeInt(AscentDecodeImageStore.Status.SUCCESS.wireCode)
                    reply.writeLong(stored.image.id)
                    reply.writeInt(stored.image.width)
                    reply.writeInt(stored.image.height)
                }
            }
        } catch (_: Throwable) {
            reply.setDataPosition(0)
            reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
        } finally {
            try {
                shared.close()
            } catch (_: Throwable) {
                // The shared memory descriptor is best-effort released on every path.
            }
        }
    }

    private fun decodeImage(data: Parcel, reply: Parcel) {
        val id = data.readLong()
        val sampleSize = data.readInt()
        val decodeFullImage = data.readInt() == 0
        val region = Rect(data.readInt(), data.readInt(), data.readInt(), data.readInt())

        when (
            val result = imageStore.decode(
                id = id,
                sampleSize = sampleSize,
                region = region.takeUnless { decodeFullImage },
            )
        ) {
            is AscentDecodeImageStore.DecodeResult.Failure -> {
                reply.writeInt(result.status.wireCode)
            }
            is AscentDecodeImageStore.DecodeResult.Success -> {
                writeDecodedBitmap(result.bitmap, reply)
            }
        }
    }

    private fun releaseImage(data: Parcel, reply: Parcel) {
        imageStore.release(data.readLong())
        reply.writeInt(AscentDecodeImageStore.Status.SUCCESS.wireCode)
    }

    private fun writeDecodedBitmap(bitmap: android.graphics.Bitmap, reply: Parcel) {
        var shared: SharedMemory? = null
        try {
            val byteCount = bitmap.byteCount
            if (byteCount <= 0 || bitmap.width.toLong() * bitmap.height > AscentDecodeImageStore.MAX_OUTPUT_PIXELS) {
                reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
                return
            }

            shared = SharedMemory.create("rm_decode_out", byteCount)
            val mapped: ByteBuffer = shared.mapReadWrite()
            try {
                bitmap.copyPixelsToBuffer(mapped)
            } finally {
                SharedMemory.unmap(mapped)
            }

            shared.setProtect(OsConstants.PROT_READ)
            reply.writeInt(AscentDecodeImageStore.Status.SUCCESS.wireCode)
            reply.writeInt(bitmap.width)
            reply.writeInt(bitmap.height)
            shared.writeToParcel(reply, 0)
        } catch (_: Throwable) {
            reply.setDataPosition(0)
            reply.writeInt(AscentDecodeImageStore.Status.INVALID_OUTPUT_OR_MEMORY.wireCode)
        } finally {
            try {
                shared?.close()
            } catch (_: Throwable) {
                // The Parcel holds its own descriptor reference after writeToParcel.
            }
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    companion object {
        const val TX_STORE_IMAGE = 1
        const val TX_DECODE_IMAGE = 2
        const val TX_RELEASE_IMAGE = 3
    }
}
