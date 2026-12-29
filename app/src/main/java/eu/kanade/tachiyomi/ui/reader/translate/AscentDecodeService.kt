package eu.kanade.tachiyomi.ui.reader.translate

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.security.SecureRandom

/**
 * Ascent's DecodeService: pages are decoded in an isolated process, so a picture that breaks the decoder takes
 * that process down and not the app. A page is stored once, then decoded whole or by region, and the pixels go
 * back in shared memory.
 */
@RequiresApi(Build.VERSION_CODES.P)
class AscentDecodeService : Service() {
    private class Stored(val bytes: ByteArray, val width: Int, val height: Int) {
        var decoder: BitmapRegionDecoder? = null
        var tried = false

        @Synchronized
        fun release() {
            decoder?.recycle()
            decoder = null
        }
    }

    private val stored = LinkedHashMap<Long, Stored>(16, 0.75f, true)
    private var storedBytes = 0L
    private val random = SecureRandom()

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (reply == null) return super.onTransact(code, data, reply, flags)
            return try {
                when (code) {
                    AscentDecodeProtocol.STORE -> store(data, reply)
                    AscentDecodeProtocol.DECODE -> decode(data, reply)
                    AscentDecodeProtocol.RELEASE -> release(data, reply)
                    else -> return super.onTransact(code, data, reply, flags)
                }
                true
            } catch (_: OutOfMemoryError) {
                reply.setDataPosition(0)
                reply.writeInt(AscentDecodeProtocol.TOO_LARGE)
                true
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun store(data: Parcel, reply: Parcel) {
        val size = data.readInt()
        val memory = try {
            SharedMemory.CREATOR.createFromParcel(data)
        } catch (_: RuntimeException) {
            null
        }
        if (memory == null || size < 1 || size > AscentDecodeProtocol.MAX_FILE || memory.size < size) {
            memory?.close()
            reply.writeInt(AscentDecodeProtocol.TOO_LARGE)
            return
        }
        val bytes = ByteArray(size)
        try {
            val buffer = memory.mapReadOnly()
            try {
                buffer.get(bytes)
            } finally {
                SharedMemory.unmap(buffer)
            }
        } finally {
            memory.close()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            reply.writeInt(AscentDecodeProtocol.UNDECODABLE)
            return
        }
        val id = keep(Stored(bytes, bounds.outWidth, bounds.outHeight))
        reply.writeInt(AscentDecodeProtocol.OK)
        reply.writeLong(id)
        reply.writeInt(bounds.outWidth)
        reply.writeInt(bounds.outHeight)
    }

    /** At most 8 pages and 96 MiB are held; the ones used longest ago go first, never the one just stored. */
    private fun keep(page: Stored): Long = synchronized(stored) {
        var id = random.nextLong()
        while (id == 0L || id in stored) id = random.nextLong()
        stored[id] = page
        storedBytes += page.bytes.size
        val entries = stored.entries.iterator()
        while ((stored.size > MAX_PAGES || storedBytes > MAX_BYTES) && entries.hasNext()) {
            val entry = entries.next()
            if (entry.key == id) break
            storedBytes -= entry.value.bytes.size
            entry.value.release()
            entries.remove()
        }
        id
    }

    private fun decode(data: Parcel, reply: Parcel) {
        val id = data.readLong()
        val sample = data.readInt().coerceIn(1, 1024)
        val whole = data.readInt() == 0
        val rect = Rect(data.readInt(), data.readInt(), data.readInt(), data.readInt())
        val page = synchronized(stored) { stored[id] }
        if (page == null) {
            reply.writeInt(AscentDecodeProtocol.GONE)
            return
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val decoded = if (whole) {
            BitmapFactory.decodeByteArray(page.bytes, 0, page.bytes.size, options)
        } else {
            if (!rect.intersect(0, 0, page.width, page.height) || rect.isEmpty) {
                reply.writeInt(AscentDecodeProtocol.TOO_LARGE)
                return
            }
            val decoder = regionDecoder(page)
            if (decoder == null) {
                reply.writeInt(AscentDecodeProtocol.NO_REGIONS)
                return
            }
            try {
                synchronized(page) { decoder.decodeRegion(rect, options) }
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IllegalStateException) {
                reply.writeInt(AscentDecodeProtocol.GONE)
                return
            }
        }
        if (decoded == null) {
            reply.writeInt(AscentDecodeProtocol.UNDECODABLE)
            return
        }
        send(decoded, reply)
    }

    private fun regionDecoder(page: Stored): BitmapRegionDecoder? = synchronized(page) {
        if (!page.tried) {
            page.tried = true
            @Suppress("DEPRECATION")
            page.decoder = runCatching {
                BitmapRegionDecoder.newInstance(page.bytes, 0, page.bytes.size, false)
            }.getOrNull()
        }
        page.decoder
    }

    private fun send(decoded: Bitmap, reply: Parcel) {
        val bitmap = try {
            if (decoded.config == Bitmap.Config.ARGB_8888) {
                decoded
            } else {
                decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
            }
        } catch (_: OutOfMemoryError) {
            decoded.recycle()
            null
        }
        if (bitmap == null) {
            reply.writeInt(AscentDecodeProtocol.TOO_LARGE)
            return
        }
        try {
            val count = bitmap.byteCount
            if (bitmap.width.toLong() * bitmap.height > AscentDecodeProtocol.MAX_PIXELS || count <= 0) {
                reply.writeInt(AscentDecodeProtocol.TOO_LARGE)
                return
            }
            SharedMemory.create("decode_out", count).use { memory ->
                val buffer = memory.mapReadWrite()
                try {
                    bitmap.copyPixelsToBuffer(buffer)
                } finally {
                    SharedMemory.unmap(buffer)
                }
                memory.setProtect(OsConstants.PROT_READ)
                reply.writeInt(AscentDecodeProtocol.OK)
                reply.writeInt(bitmap.width)
                reply.writeInt(bitmap.height)
                memory.writeToParcel(reply, 0)
            }
        } catch (e: ErrnoException) {
            logcat(LogPriority.WARN) { "no shared memory for ${bitmap.width}x${bitmap.height}: ${e.errno}" }
            reply.setDataPosition(0)
            reply.writeInt(AscentDecodeProtocol.TOO_LARGE)
        } finally {
            bitmap.recycle()
        }
    }

    private fun release(data: Parcel, reply: Parcel) {
        val id = data.readLong()
        synchronized(stored) {
            stored.remove(id)?.let {
                storedBytes -= it.bytes.size
                it.release()
            }
        }
        reply.writeInt(AscentDecodeProtocol.OK)
    }

    override fun onDestroy() {
        synchronized(stored) {
            stored.values.forEach { it.release() }
            stored.clear()
        }
        super.onDestroy()
    }

    private companion object {
        const val MAX_PAGES = 8
        const val MAX_BYTES = 96L * 1024 * 1024
    }
}
