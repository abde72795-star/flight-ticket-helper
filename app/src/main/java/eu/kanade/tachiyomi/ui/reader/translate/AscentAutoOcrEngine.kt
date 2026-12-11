package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException

/**
 * Automatic OCR routing reconstructed from Ascent's decompiled controller (p000_znh)
 * and recogniser manager (p000_n9i).
 *
 * Proven Ascent behaviour:
 * - ML Kit is attempted first when its recogniser is available and configured first.
 * - PP-OCR is selected when ML Kit is unavailable/has been marked gone, not merely
 *   because ML Kit returned an empty page.
 * - PP recognisers are language/script-specific and are managed separately.
 *
 * This coordinator implements the ML Kit-first / unavailable-only fallback decision.
 * The PP engine owns model selection and session lifecycle. This is not a claim that
 * every Ascent setting/state has already been ported.
 */
class AscentAutoOcrEngine(
    private val mlKit: OcrEngine,
    private val paddleV5: OcrEngine,
) : OcrEngine {
    override val id = "ascent-mlkit-first-pp-when-mlkit-unavailable-r1"

    data class Decision(
        val engineId: String,
        val reason: String,
        val elapsedMs: Long,
        val blockCount: Int,
        val failures: List<String>,
    )

    @Volatile
    var lastDecision: Decision? = null
        private set

    @Volatile
    private var mlKitMarkedUnavailable = false

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val started = SystemClock.elapsedRealtime()
        val failures = mutableListOf<String>()

        if (!mlKitMarkedUnavailable) {
            try {
                // Ascent's normal path returns ML Kit's result directly, including an empty
                // result. Empty OCR is not proof that the ML Kit runtime is unavailable.
                val result = mlKit.recognise(bitmap, sourceLanguage)
                lastDecision = Decision(
                    engineId = mlKit.id,
                    reason = if (result.isEmpty()) {
                        "ML Kit was available and returned no text; Ascent-compatible routing does not switch engines on empty output."
                    } else {
                        "ML Kit first: recogniser completed successfully."
                    },
                    elapsedMs = SystemClock.elapsedRealtime() - started,
                    blockCount = result.size,
                    failures = emptyList(),
                )
                return result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (!isMlKitUnavailable(error)) throw error
                mlKitMarkedUnavailable = true
                failures += "ML Kit unavailable: ${error.message ?: error.javaClass.simpleName}"
            }
        } else {
            failures += "ML Kit was previously marked unavailable for this process."
        }

        val result = try {
            paddleV5.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            failures += "PP-OCR fallback: ${error.message ?: error.javaClass.simpleName}"
            lastDecision = Decision(
                engineId = "none",
                reason = "ML Kit unavailable and PP-OCR fallback failed.",
                elapsedMs = SystemClock.elapsedRealtime() - started,
                blockCount = 0,
                failures = failures.toList(),
            )
            throw PageTranslationException(failures.joinToString("; "), error)
        }

        lastDecision = Decision(
            engineId = if (result.isEmpty()) "none" else paddleV5.id,
            reason = if (result.isEmpty()) {
                "ML Kit unavailable; PP-OCR was attempted but returned no text. Check model availability and recogniser status."
            } else {
                "ML Kit unavailable; PP-OCR selected the recogniser for the requested language/script."
            },
            elapsedMs = SystemClock.elapsedRealtime() - started,
            blockCount = result.size,
            failures = failures.toList(),
        )
        return result
    }

    private fun isMlKitUnavailable(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is NoClassDefFoundError || current is LinkageError) return true
            val message = current.message.orEmpty()
            if (message.contains("optional module", ignoreCase = true) ||
                message.contains("MlKitGone", ignoreCase = true) ||
                message.contains("ML Kit cannot be had", ignoreCase = true) ||
                message.contains("Google Play services", ignoreCase = true) ||
                message.contains("com.google.mlkit", ignoreCase = true)
            ) return true
            current = current.cause
        }
        return false
    }
}
