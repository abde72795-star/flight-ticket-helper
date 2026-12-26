package eu.kanade.tachiyomi.ui.reader.translate

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import java.io.File
import kotlin.coroutines.CoroutineContext

/**
 * Fully on-device PP-OCRv5 Mobile inference through Tencent NCNN and OpenCV-mobile.
 * Native libraries are part of the APK; OCR weights are downloaded once into app-private storage.
 */
class NcnnPaddleOcrEngine(
    context: Context,
    private val client: OkHttpClient,
    private val confidenceThresholdPercent: () -> Int = { 0 },
    private val useVulkan: () -> Boolean = { false }, // KMK
) : OcrEngine {
    // KMK --> the experiment keeps its own cache entries, so CPU and Vulkan results can be compared
    override val id: String
        get() = if (useVulkan()) "$BASE_ID-vk" else BASE_ID

    /** What the loaded native engine was asked for; a changed switch reloads it. */
    private var loadedWithVulkan = false
    // KMK <--

    private val appContext = context.applicationContext // KMK
    private val modelDirectory = File(context.applicationContext.filesDir, "ocr-models/ppocrv5-ncnn")
    private val memoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var ready = false

    @Volatile private var nativeFailure: String? = null

    @Volatile private var retryAtMs = 0L
    private var retryDelayMs = INITIAL_RETRY_DELAY_MS

    @Volatile private var lastUseAtMs = SystemClock.elapsedRealtime()

    init {
        context.applicationContext.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                override fun onLowMemory() {
                    scheduleNativeRelease("onLowMemory")
                }

                override fun onTrimMemory(level: Int) {
                    if (
                        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                        (
                            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
                                SystemClock.elapsedRealtime() - lastUseAtMs > 30_000L
                            )
                    ) {
                        scheduleNativeRelease("onTrimMemory($level)")
                    }
                }
            },
        )
    }

    private fun scheduleNativeRelease(reason: String) {
        memoryScope.launch {
            synchronized(this@NcnnPaddleOcrEngine) {
                if (ready) {
                    runCatching { nativeClose() }
                        .onFailure { logcat(LogPriority.WARN, it) { "NCNN release failed after $reason" } }
                    ready = false
                }
            }
        }
    }

    @Synchronized
    private fun ensureReady(): Boolean {
        // KMK -->
        val vulkan = useVulkan() && !vulkanFailed
        if (ready && loadedWithVulkan == vulkan) return true
        if (ready) {
            nativeClose()
            ready = false
        }
        // KMK <--
        if (!nativeAvailable || nativeFailure != null) return false
        val now = SystemClock.elapsedRealtime()
        if (now < retryAtMs) return false
        return try {
            downloadModels()
            val nativeReady = nativeInit(modelDirectory.absolutePath, vulkan) // KMK
            if (!nativeReady) {
                listOf(
                    "PP_OCRv5_mobile_det.ncnn.param",
                    "PP_OCRv5_mobile_det.ncnn.bin",
                    "PP_OCRv5_mobile_rec.ncnn.param",
                    "PP_OCRv5_mobile_rec.ncnn.bin",
                ).forEach { File(modelDirectory, it).delete() }
                error("NCNN native model initialisation returned false; model files were invalidated.")
            }
            ready = true
            loadedWithVulkan = vulkan // KMK
            retryAtMs = 0L
            retryDelayMs = INITIAL_RETRY_DELAY_MS
            true
        } catch (error: LinkageError) {
            nativeFailure = error.message ?: error.javaClass.simpleName
            logcat(LogPriority.ERROR, error) { "PP-OCRv5 NCNN native method linkage failed; disabling this runtime" }
            false
        } catch (error: Exception) {
            logcat(LogPriority.ERROR, error) { "PP-OCRv5 NCNN initialisation failed; backing off" }
            retryAtMs = now + retryDelayMs
            retryDelayMs = (retryDelayMs * 2L).coerceAtMost(MAX_RETRY_DELAY_MS)
            false
        }
    }

    // KMK -->
    override suspend fun warm(sourceLanguage: String) {
        withIOContext { ensureReady() }
    }
    // KMK <--

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> = try {
        withIOContext {
            if (!nativeAvailable) {
                throw PageTranslationException("PP-OCRv5 NCNN native runtime is unavailable in this APK.")
            }
            val safe = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw PageTranslationException("Could not copy the hardware bitmap for NCNN OCR.")
            } else {
                bitmap
            }
            try {
                val context = currentCoroutineContext() // KMK
                val rows = synchronized(this@NcnnPaddleOcrEngine) {
                    if (!ensureReady()) {
                        throw PageTranslationException("PP-OCRv5 NCNN models are unavailable or still in retry backoff.")
                    }
                    recogniseNative(safe, confidenceThresholdPercent().coerceIn(0, 100) / 100f, context) // KMK
                        .also { lastUseAtMs = SystemClock.elapsedRealtime() }
                }
                rows.mapNotNull { row ->
                    val p = row.split('\t', limit = 6)
                    if (p.size < 6) return@mapNotNull null
                    val left = p[0].toIntOrNull() ?: return@mapNotNull null
                    val top = p[1].toIntOrNull() ?: return@mapNotNull null
                    val right = p[2].toIntOrNull() ?: return@mapNotNull null
                    val bottom = p[3].toIntOrNull() ?: return@mapNotNull null
                    val confidence = p[4].toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..1f }
                    p[5].trim().takeIf { it.isNotEmpty() }?.let {
                        TextBlock(Rect(left, top, right, bottom), it, confidence = confidence)
                    }
                }.let { blocks -> PaddleOcrMath.orderBlocks(blocks) }
            } finally {
                if (safe !== bitmap) safe.recycle()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: PageTranslationException) {
        throw e
    } catch (e: Throwable) {
        logcat(LogPriority.WARN, e) { "PP-OCRv5 NCNN inference failed" }
        throw PageTranslationException("PP-OCRv5 NCNN could not read this page: ${e.message ?: e.javaClass.simpleName}", e)
    }

    // KMK -->
    /** Call while holding this engine's monitor. */
    private fun recogniseNative(bitmap: Bitmap, threshold: Float, context: CoroutineContext): Array<String> =
        try {
            try {
                nativeRecognise(bitmap, threshold)
            } catch (error: IllegalStateException) {
                // Vulkan failed and the native side has reloaded the same models on the CPU: read once more.
                vulkanFailed = true
                loadedWithVulkan = false
                logcat(LogPriority.WARN, error) { "PP-OCRv5 NCNN Vulkan failed; using the CPU until the app restarts" }
                context.ensureActive() // a cancelled page is not read again
                nativeRecognise(bitmap, threshold)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: RuntimeException) {
            // The native engine may be gone; load it again for the next page.
            nativeClose()
            ready = false
            throw error
        }
    // KMK <--

    /** Download to .part, validate against the pinned SHA-256, then atomically publish each model file. */
    private fun downloadModels() {
        check(modelDirectory.exists() || modelDirectory.mkdirs()) { "Could not create NCNN model directory" }
        // KMK -->
        val manifest = OcrModelManifest.get(appContext)
        val names = listOf(
            "PP_OCRv5_mobile_det.ncnn.param",
            "PP_OCRv5_mobile_det.ncnn.bin",
            "PP_OCRv5_mobile_rec.ncnn.param",
            "PP_OCRv5_mobile_rec.ncnn.bin",
        )
        for (name in names) {
            val model = manifest.require(NCNN_REPO, "app/src/main/assets/$name")
            val target = File(modelDirectory, name)
            if (target.length() > MIN_MODEL_BYTES && OcrModelIntegrity.isTrusted(target, model.sha256)) continue
            val temporary = File(modelDirectory, "$name.part")
            try {
                val request = Request.Builder().url(model.url).build()
                client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "NCNN model download failed: HTTP ${response.code} ($name)" }
                    val body = response.body ?: error("Empty NCNN model response: $name")
                    temporary.outputStream().use { output ->
                        body.byteStream().use { input -> input.copyTo(output) }
                    }
                }
                check(temporary.isFile && temporary.length() > MIN_MODEL_BYTES) { "Downloaded NCNN model is empty or truncated: $name" }
                OcrModelIntegrity.publish(temporary, target, model.sha256)
            } catch (error: Throwable) {
                temporary.delete()
                throw error
            }
        }
        // KMK <--
    }

    private external fun nativeInit(modelDirectory: String, useVulkan: Boolean): Boolean // KMK
    private external fun nativeRecognise(bitmap: Bitmap, detectorConfidenceThreshold: Float): Array<String>
    private external fun nativeClose()

    companion object {
        // KMK -->
        private const val BASE_ID = "pp-ocrv5-mobile-ncnn-20261211-r3"

        /** A driver that failed once is not tried again while the app lives. */
        @Volatile private var vulkanFailed = false

        // KMK <--
        private const val MIN_MODEL_BYTES = 1024L
        private const val NCNN_REPO = "nihui/ncnn-android-ppocrv5" // KMK
        private const val INITIAL_RETRY_DELAY_MS = 30_000L
        private const val MAX_RETRY_DELAY_MS = 600_000L
        private val nativeAvailable = runCatching { System.loadLibrary("kodomo_ppocr_ncnn") }.isSuccess
    }
}
