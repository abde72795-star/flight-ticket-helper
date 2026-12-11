package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Ascent-informed mixed OCR coordinator.
 *
 * Normal path:
 * 1. ML Kit reads all available configured script families.
 * 2. The language/script-selected PP model recognises only regions not covered by ML Kit (Manga FP32 for CJK).
 * 3. Both sets of original geometries are retained and ordered before the shared translation gate.
 *
 * If ML Kit's runtime is unavailable, the language/script-selected PP model reads the complete page. A closed ML Kit
 * recogniser is a lifecycle/cancellation condition and is deliberately not treated as a
 * permanent engine failure. Optional-module errors use PP-OCR for the current page only;
 * subsequent pages may retry ML Kit, matching Ascent's special handling.
 */
class AscentAutoOcrEngine(
    private val mlKit: OcrEngine,
    private val paddleV5: UncoveredOcrEngine,
    private val paddleManga: UncoveredOcrEngine = paddleV5,
) : OcrEngine {
    override val id = "ascent-mixed-mlkit-plus-language-routed-ppocr-r3"

    data class Decision(
        val engineId: String,
        val reason: String,
        val elapsedMs: Long,
        val mlKitBlocks: Int,
        val ppOcrBlocks: Int,
        val calls: Int,
        val failures: List<String>,
    )

    @Volatile
    var lastDecision: Decision? = null
        private set

    /**
     * Coroutine-scoped page collector: region OCR can suspend/yield between crops, and multiple
     * prefetched pages may interleave. A context collector keeps their diagnostics separate.
     */
    class DiagnosticCollector : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<DiagnosticCollector>

        private val decisions = ArrayList<Decision>()

        fun add(decision: Decision) {
            synchronized(decisions) { decisions += decision }
        }

        fun summary(): Decision? = synchronized(decisions) {
            if (decisions.isEmpty()) return@synchronized null
            Decision(
                engineId = decisions.asSequence()
                    .flatMap { it.engineId.split("+").asSequence() }
                    .filter { it.isNotBlank() && it != "none" }
                    .distinct()
                    .ifEmpty { sequenceOf("none") }
                    .joinToString("+"),
                reason = decisions.map { it.reason }.distinct().joinToString(" | "),
                elapsedMs = decisions.sumOf { it.elapsedMs },
                mlKitBlocks = decisions.sumOf { it.mlKitBlocks },
                ppOcrBlocks = decisions.sumOf { it.ppOcrBlocks },
                calls = decisions.sumOf { it.calls },
                failures = decisions.flatMap { it.failures }.distinct(),
            )
        }
    }

    private suspend fun recordDecision(decision: Decision) {
        lastDecision = decision
        currentCoroutineContext()[DiagnosticCollector]?.add(decision)
    }

    @Volatile
    private var mlKitMarkedUnavailable = false

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val started = SystemClock.elapsedRealtime()
        val failures = mutableListOf<String>()

        if (!mlKitMarkedUnavailable) {
            val mlKitBlocks = try {
                mlKit.recognise(bitmap, sourceLanguage)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isRecogniserClosed(error)) throw error
                failures += "ML Kit: ${error.message ?: error.javaClass.simpleName}"
                if (!isOptionalModuleMissing(error)) {
                    mlKitMarkedUnavailable = true
                }
                null
            } catch (error: LinkageError) {
                failures += "ML Kit runtime: ${error.message ?: error.javaClass.simpleName}"
                mlKitMarkedUnavailable = true
                null
            }

            if (mlKitBlocks != null) {
                // Use the manga-specialised FP32 model for Japanese/Chinese pages, including
                // Auto language detection when ML Kit's returned text reveals the CJK script.
                val ppEngine = selectPaddleEngine(sourceLanguage, mlKitBlocks)
                // Keep successful ML Kit regions, and ask PP-OCR only for boxes it did not cover.
                val missedBlocks = try {
                    ppEngine.recogniseUncovered(bitmap, sourceLanguage, mlKitBlocks)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    failures += "PP-OCR missed-region pass: ${error.message ?: error.javaClass.simpleName}"
                    null
                }

                val ppBlocks = missedBlocks ?: run {
                    // If the locator/model cannot run, use the conventional PP full-page path
                    // rather than silently shipping an incomplete ML Kit result.
                    failures += "PP-OCR could not isolate uncovered regions; using full-page fallback."
                    try {
                        ppEngine.recognise(bitmap, sourceLanguage)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        failures += "PP-OCR full-page fallback: ${error.message ?: error.javaClass.simpleName}"
                        if (mlKitBlocks.isEmpty()) {
                            // Do not turn a failed model download/runtime into a false "blank page".
                            recordDecision(
                                Decision(
                                    engineId = "none",
                                    reason = "ML Kit returned no text and PP-OCR missed-region/full-page recovery failed.",
                                    elapsedMs = SystemClock.elapsedRealtime() - started,
                                    mlKitBlocks = 0,
                                    ppOcrBlocks = 0,
                                    calls = 1,
                                    failures = failures.toList(),
                                ),
                            )
                            throw PageTranslationException(failures.joinToString("; "), error)
                        }
                        emptyList()
                    }
                }

                val combined = mergeWithoutDuplicates(mlKitBlocks, ppBlocks)
                recordDecision(Decision(
                    engineId = if (ppBlocks.isEmpty()) mlKit.id else "${mlKit.id}+${ppEngine.id}",
                    reason = when {
                        failures.isNotEmpty() -> "ML Kit results retained; PP-OCR attempted missing-region recovery with fallback."
                        ppBlocks.isEmpty() -> "ML Kit completed; PP-OCR found no additional uncovered text."
                        else -> "ML Kit completed first; PP-OCRv5 supplied only regions ML Kit had not read."
                    },
                    elapsedMs = SystemClock.elapsedRealtime() - started,
                    mlKitBlocks = mlKitBlocks.size,
                    ppOcrBlocks = ppBlocks.size,
                    calls = 1,
                    failures = failures.toList(),
                ))
                return combined
            }
        } else {
            failures += "ML Kit was previously marked unavailable for this process."
        }

        val ppEngine = selectPaddleEngine(sourceLanguage, emptyList())
        val ppBlocks = try {
            ppEngine.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            failures += "PP-OCR full-page fallback: ${error.message ?: error.javaClass.simpleName}"
            recordDecision(Decision(
                engineId = "none",
                reason = "ML Kit unavailable and PP-OCR full-page recognition failed.",
                elapsedMs = SystemClock.elapsedRealtime() - started,
                mlKitBlocks = 0,
                ppOcrBlocks = 0,
                calls = 1,
                failures = failures.toList(),
            ))
            throw PageTranslationException(failures.joinToString("; "), error)
        }

        recordDecision(Decision(
            engineId = if (ppBlocks.isEmpty()) "none" else ppEngine.id,
            reason = if (ppBlocks.isEmpty()) {
                "ML Kit unavailable; ${ppEngine.id} completed but returned no text."
            } else {
                "ML Kit unavailable; ${ppEngine.id} read the complete page using the language/script-specific recogniser."
            },
            elapsedMs = SystemClock.elapsedRealtime() - started,
            mlKitBlocks = 0,
            ppOcrBlocks = ppBlocks.size,
            calls = 1,
            failures = failures.toList(),
        ))
        return ppBlocks
    }

    private fun selectPaddleEngine(
        sourceLanguage: String,
        mlKitBlocks: List<TextBlock>,
    ): UncoveredOcrEngine {
        val language = sourceLanguage.trim().lowercase(java.util.Locale.ROOT)
            .substringBefore('-')
            .substringBefore('_')
        val explicitCjk = language in setOf("ja", "jpn", "japan", "zh", "cmn", "yue", "ch", "chinese")
        val detectedCjk = mlKitBlocks.any { ScriptDetector.detect(it.text) in setOf(Script.JAPANESE, Script.CHINESE) }
        return if (explicitCjk || detectedCjk) paddleManga else paddleV5
    }

    private fun isRecogniserClosed(error: Exception): Boolean =
        generateSequence(error as Throwable?) { it.cause }
            .any { it.javaClass.simpleName.contains("RecogniserClosed", ignoreCase = true) }

    private fun isOptionalModuleMissing(error: Exception): Boolean =
        generateSequence(error as Throwable?) { it.cause }
            .any { it.message?.contains("optional module", ignoreCase = true) == true }

    private fun mergeWithoutDuplicates(
        primary: List<TextBlock>,
        supplemental: List<TextBlock>,
    ): List<TextBlock> {
        if (supplemental.isEmpty()) return PaddleOcrMath.orderBlocks(primary)
        val merged = ArrayList<TextBlock>(primary.size + supplemental.size)
        merged.addAll(primary)
        for (candidate in supplemental) {
            val overlaps = primary.any { existing ->
                val a = existing.box
                val b = candidate.box
                val width = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
                val height = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
                val candidateArea = b.width().coerceAtLeast(1).toLong() * b.height().coerceAtLeast(1)
                width.toLong() * height / candidateArea.toFloat() >= 0.90f
            }
            if (!overlaps) merged += candidate
        }
        return PaddleOcrMath.orderBlocks(merged)
    }
}
