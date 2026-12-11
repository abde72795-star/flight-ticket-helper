package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException

/**
 * Ascent-style automatic route: try ML Kit first, then use the language-routed PP-OCRv5
 * recogniser when ML Kit is unavailable or yields no usable text.
 * Explicit engine modes remain strict and user-controlled.
 */
class AscentAutoOcrEngine(
    private val mlKit: OcrEngine,
    private val paddleV5: OcrEngine,
) : OcrEngine {
    override val id = "ascent-auto-mlkit-first-paddle-v5-fallback-r1"

    data class Decision(val engineId: String, val reason: String, val elapsedMs: Long, val blockCount: Int)

    @Volatile
    var lastDecision: Decision? = null
        private set

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val started = SystemClock.elapsedRealtime()
        var primaryFailure: Throwable? = null
        val primary = try {
            mlKit.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            primaryFailure = error
            emptyList()
        }

        if (primary.isNotEmpty()) {
            lastDecision = Decision(mlKit.id, "ML Kit returned usable text; PP-OCR fallback was not needed", SystemClock.elapsedRealtime() - started, primary.size)
            return primary
        }

        val fallback = try {
            paddleV5.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            lastDecision = Decision(paddleV5.id, "ML Kit produced no text or failed; PP-OCR fallback failed: " + error.message, SystemClock.elapsedRealtime() - started, 0)
            throw error
        }

        val reason = if (primaryFailure == null) "ML Kit returned no usable text; PP-OCR fallback was used" else "ML Kit failed: " + primaryFailure.message + "; PP-OCR fallback was used"
        lastDecision = Decision(paddleV5.id, reason, SystemClock.elapsedRealtime() - started, fallback.size)
        return fallback
    }
}