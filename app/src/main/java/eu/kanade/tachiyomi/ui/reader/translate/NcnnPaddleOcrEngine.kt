package eu.kanade.tachiyomi.ui.reader.translate

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat

/** Fully on-device PP-OCRv5 Mobile inference through Tencent NCNN and OpenCV-mobile. */
class NcnnPaddleOcrEngine(
    context: Context,
    private val confidenceThresholdPercent: () -> Int = { 0 },
) : OcrEngine {
    override val id = "pp-ocrv5-mobile-ncnn-20261020-r2"
    private val assets = context.applicationContext.assets
    private val ready by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        nativeAvailable && runCatching { nativeInit(assets) }.onFailure {
            logcat(LogPriority.ERROR, it) { "PP-OCRv5 NCNN initialisation failed" }
        }.getOrDefault(false)
    }

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        if (!ready) return emptyList()
        return try {
            withIOContext {
                val safe = if (bitmap.config == Bitmap.Config.HARDWARE) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return@withIOContext emptyList()
                } else bitmap
                try {
                    nativeRecognise(safe, confidenceThresholdPercent().coerceIn(0, 100) / 100f).mapNotNull { row ->
                        val p = row.split('\t', limit = 6)
                        if (p.size < 6) return@mapNotNull null
                        val l = p[0].toIntOrNull() ?: return@mapNotNull null
                        val t = p[1].toIntOrNull() ?: return@mapNotNull null
                        val r = p[2].toIntOrNull() ?: return@mapNotNull null
                        val b = p[3].toIntOrNull() ?: return@mapNotNull null
                        val confidence = p[4].toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..1f }
                        p[5].trim().takeIf { it.isNotEmpty() }?.let {
                            TextBlock(Rect(l, t, r, b), it, confidence = confidence)
                        }
                    }.let { blocks -> PaddleOcrMath.orderBlocks(blocks) }
                } finally { if (safe !== bitmap) safe.recycle() }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "PP-OCRv5 NCNN inference failed" }
            emptyList()
        }
    }

    private external fun nativeInit(assetManager: AssetManager): Boolean
    private external fun nativeRecognise(bitmap: Bitmap, detectorConfidenceThreshold: Float): Array<String>
    private external fun nativeClose()

    companion object {
        private val nativeAvailable = runCatching { System.loadLibrary("kodomo_ppocr_ncnn") }.isSuccess
    }
}
