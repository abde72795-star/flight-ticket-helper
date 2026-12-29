package eu.kanade.tachiyomi.ui.reader.translate

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Build
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import android.os.SharedMemory
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Ascent's client of the decoding process (opc). It binds when first asked, lets go after a minute without work,
 * and stops asking for good when the process cannot be had. A null answer means: decode in this process.
 */
internal object AscentDecodeClient {
    private const val CONNECT_MS = 5_000L
    private const val IDLE_MS = 60_000L
    private const val MAX_REFUSALS = 2
    private const val MAX_TIMEOUTS = 3
    private const val SMALL_PHONE = 1L shl 30

    private val lock = Any()
    private val connecting = Any()
    private var binder: IBinder? = null
    private var bound = false
    private var everConnected = false
    private var refusals = 0
    private var timeouts = 0
    private var working = 0
    private var latch = CountDownLatch(1)
    private val deaths = HashMap<Int, Int>()

    @Volatile
    private var off = Build.VERSION.SDK_INT < Build.VERSION_CODES.P

    private val context by lazy { Injekt.get<Application>() }
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val idle = Runnable { synchronized(lock) { if (working == 0) unbind() } }

    private val small by lazy {
        val info = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(info)
        info.totalMem in 1..SMALL_PHONE
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(lock) {
                binder = service
                everConnected = true
                refusals = 0
                timeouts = 0
                latch.countDown()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                binder = null
                latch = CountDownLatch(1)
            }
        }

        override fun onBindingDied(name: ComponentName?) = synchronized(lock) { unbind() }

        override fun onNullBinding(name: ComponentName?) = synchronized(lock) { unbind() }
    }

    /**
     * The whole page sampled [sample] times, mutable, or null when this process has to decode it itself.
     * A file that took the decoding process down twice is refused: decoding it here would take the app down.
     */
    fun decode(bytes: ByteArray, sample: Int): Bitmap? {
        if (off || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        if (bytes.isEmpty() || bytes.size > AscentDecodeProtocol.MAX_FILE) return null
        if (Looper.myLooper() == Looper.getMainLooper() || small) return null
        val key = bytes.contentHashCode()
        if (synchronized(lock) { (deaths[key] ?: 0) >= 2 }) {
            throw PageTranslationException("Could not decode the image")
        }
        synchronized(lock) { working++ }
        handler.removeCallbacks(idle)
        try {
            val service = connect() ?: return null
            return ask(service, bytes, sample)
        } catch (e: DeadObjectException) {
            logcat(LogPriority.INFO) { "decoding process gone" }
            synchronized(lock) { deaths[key] = (deaths[key] ?: 0) + 1 }
            return null
        } catch (e: RemoteException) {
            logcat(LogPriority.INFO) { "decoding call failed: ${e.javaClass.simpleName}" }
            return null
        } catch (e: ErrnoException) {
            logcat(LogPriority.INFO) { "no shared memory: ${e.errno}" }
            return null
        } catch (e: RuntimeException) {
            logcat(LogPriority.INFO) { "decoding call failed: ${e.javaClass.simpleName}" }
            return null
        } finally {
            synchronized(lock) { working-- }
            handler.postDelayed(idle, IDLE_MS)
        }
    }

    private fun connect(): IBinder? {
        synchronized(connecting) {
            val waitFor = synchronized(lock) {
                binder?.takeIf { it.isBinderAlive }?.let { return it }
                if (!bound) {
                    latch = CountDownLatch(1)
                    val intent = Intent(context, AscentDecodeService::class.java)
                    bound = runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
                        .getOrDefault(false)
                    if (!bound) {
                        runCatching { context.unbindService(connection) }
                        refusals++
                        if (!everConnected || refusals >= MAX_REFUSALS) off = true
                        return null
                    }
                }
                latch
            }
            val connected = waitFor.await(CONNECT_MS, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                if (!connected) {
                    timeouts++
                    if (!everConnected || timeouts >= MAX_TIMEOUTS) off = true
                    logcat(LogPriority.WARN) { "the decoding process did not connect in $CONNECT_MS ms" }
                    unbind()
                }
                return binder?.takeIf { it.isBinderAlive }
            }
        }
    }

    /** Held [lock] only. */
    private fun unbind() {
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        binder = null
        latch.countDown()
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun ask(service: IBinder, bytes: ByteArray, sample: Int): Bitmap? {
        val id = SharedMemory.create("decode_in", bytes.size).use { memory ->
            val buffer = memory.mapReadWrite()
            try {
                buffer.put(bytes)
            } finally {
                SharedMemory.unmap(buffer)
            }
            memory.setProtect(OsConstants.PROT_READ)
            call(service, AscentDecodeProtocol.STORE, {
                writeInt(bytes.size)
                memory.writeToParcel(this, 0)
            }) { if (readInt() == AscentDecodeProtocol.OK) readLong() else null }
        } ?: return null
        try {
            return call(service, AscentDecodeProtocol.DECODE, {
                writeLong(id)
                writeInt(sample)
                writeInt(0) // the whole page
                repeat(4) { writeInt(0) }
            }) { if (readInt() == AscentDecodeProtocol.OK) bitmap(this) else null }
        } finally {
            runCatching { call(service, AscentDecodeProtocol.RELEASE, { writeLong(id) }) { readInt() } }
        }
    }

    private fun <T> call(service: IBinder, code: Int, write: Parcel.() -> Unit, read: Parcel.() -> T?): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.write()
            if (service.transact(code, data, reply, 0)) reply.read() else null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun bitmap(reply: Parcel): Bitmap? {
        val width = reply.readInt()
        val height = reply.readInt()
        SharedMemory.CREATOR.createFromParcel(reply).use { memory ->
            val size = width.toLong() * height * 4
            if (width < 1 || height < 1 || size > AscentDecodeProtocol.MAX_PIXELS * 4 || memory.size < size) return null
            val bitmap = try {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                return null
            }
            val buffer = memory.mapReadOnly()
            try {
                buffer.limit(size.toInt())
                bitmap.copyPixelsFromBuffer(buffer)
            } finally {
                SharedMemory.unmap(buffer)
            }
            return bitmap
        }
    }
}
