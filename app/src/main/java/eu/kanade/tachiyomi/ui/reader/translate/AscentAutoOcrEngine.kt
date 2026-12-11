package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException

/**
 * Hybrid automatic OCR coordinator modelled on the observable Ascent pipeline:
 * keep ML Kit readings, run PP-OCR as a complementary recogniser, then retain Paddle
 * lines only where ML Kit did not already read the same image region.
 *
 * This is deliberately not a "first non-empty result wins" fallback. The two engines
 * contribute to one page result. Manual engine modes do not use this coordinator.
 */
class AscentAutoOcrEngine(
    private val mlKit: OcrEngine,
    private val paddleV5: OcrEngine,
) : OcrEngine {
    override val id = "ascent-hybrid-mlkit-plus-ppocrv5-region-merge-r2"

    data class Decision(
        val engineId: String,
        val reason: String,
        val elapsedMs: Long,
        val blockCount: Int,
        val mlKitBlocks: Int,
        val paddleBlocks: Int,
        val recoveredBlocks: Int,
        val failures: List<String>,
    )

    @Volatile
    var lastDecision: Decision? = null
        private set

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val started = SystemClock.elapsedRealtime()
        val failures = mutableListOf<String>()

        val ml = try {
            mlKit.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            failures += "ML Kit: ${error.message ?: error.javaClass.simpleName}"
            emptyList()
        }

        // Ascent's decompiled residual path does not discard ML Kit output: PP-OCR reads
        // detector boxes which ML Kit missed. This implementation approximates that
        // complementary merge with the existing full-page PP engine and spatial filtering.
        val pp = try {
            paddleV5.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            failures += "PP-OCRv5: ${error.message ?: error.javaClass.simpleName}"
            emptyList()
        }

        val recovered = pp.filter { candidate -> ml.none { existing -> sameRegion(existing, candidate) } }
        val merged = PaddleOcrMath.orderBlocks(ml + recovered)

        val route = when {
            ml.isNotEmpty() && recovered.isNotEmpty() -> "ML Kit + PP-OCRv5 complementary region recovery"
            ml.isNotEmpty() -> "ML Kit supplied all retained regions; PP-OCRv5 added no uncovered region"
            recovered.isNotEmpty() -> "PP-OCRv5 supplied text because ML Kit returned no usable regions"
            else -> "Neither recogniser returned usable text"
        }
        lastDecision = Decision(
            engineId = when {
                ml.isNotEmpty() && recovered.isNotEmpty() -> "${mlKit.id}+${paddleV5.id}"
                ml.isNotEmpty() -> mlKit.id
                recovered.isNotEmpty() -> paddleV5.id
                else -> "none"
            },
            reason = route,
            elapsedMs = SystemClock.elapsedRealtime() - started,
            blockCount = merged.size,
            mlKitBlocks = ml.size,
            paddleBlocks = pp.size,
            recoveredBlocks = recovered.size,
            failures = failures.toList(),
        )

        if (merged.isEmpty() && failures.size == 2) {
            throw PageTranslationException("Automatic OCR failed. " + failures.joinToString("; "))
        }
        return merged
    }

    private fun sameRegion(first: TextBlock, second: TextBlock): Boolean {
        val a = first.box
        val b = second.box
        val width = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
        val height = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
        val intersection = width.toLong() * height
        val smallerArea = minOf(
            (a.width()).coerceAtLeast(1).toLong() * a.height().coerceAtLeast(1),
            (b.width()).coerceAtLeast(1).toLong() * b.height().coerceAtLeast(1),
        )
        // At least 60% of the smaller line's area must overlap to be considered read.
        return intersection * 100 >= smallerArea * 60
    }
}
