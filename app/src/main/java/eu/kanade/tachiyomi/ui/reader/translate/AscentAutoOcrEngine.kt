package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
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

    // KMK -->
    override suspend fun prefetchModels(sourceLanguage: String) =
        paddleFor(sourceLanguage).prefetchModels(sourceLanguage)

    override suspend fun warm(sourceLanguage: String) {
        try {
            mlKit.warm(sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Optional: recognition keeps its normal fallback path.
        }
        paddleFor(sourceLanguage).warm(sourceLanguage)
    }

    private fun paddleFor(sourceLanguage: String) =
        if (OcrLanguageProfiles.prefersManga(sourceLanguage)) paddleManga else paddleV5
    // KMK <--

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
                val ppLanguage = OcrLanguageProfiles.recognitionLanguage(sourceLanguage, mlKitBlocks)
                // KMK -->
                // Lines ML Kit is unsure of are not counted as read, so PP-OCR reads those places too.
                val doubted = mlKitBlocks.filter { DoubtedReading.isDoubted(it, sourceLanguage) }
                val confident = if (doubted.isEmpty()) mlKitBlocks else mlKitBlocks.filter { it !in doubted }
                // KMK <--
                // Keep successful ML Kit regions, and ask PP-OCR only for boxes it did not cover.
                val missedBlocks = runRecoverableOcr(
                    action = { ppEngine.recogniseUncovered(bitmap, ppLanguage, confident) },
                    onFailure = { error ->
                        failures += "PP-OCR missed-region pass: ${error.message ?: error.javaClass.simpleName}"
                        null
                    },
                )

                val ppBlocks = missedBlocks?.takeIf { it.isNotEmpty() || mlKitBlocks.isNotEmpty() } ?: run {
                    // A successful detector pass that returns no regions is not proof of a blank
                    // page when ML Kit also returned nothing. Verify once with the full-page PP path.
                    failures += if (missedBlocks == null) {
                        "PP-OCR could not isolate uncovered regions; using full-page fallback."
                    } else {
                        "ML Kit and PP detector returned no readable text; verifying with full-page PP-OCR."
                    }
                    runRecoverableOcr(
                        action = { ppEngine.recognise(bitmap, ppLanguage) },
                        onFailure = { error ->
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
                        },
                    )
                }

                // KMK -->
                val checked = DoubtedReading.merge(confident, doubted, ppBlocks)
                val combined = PaddleOcrMath.orderBlocks(checked.lines)
                // KMK <--
                recordDecision(
                    Decision(
                        engineId = if (ppBlocks.isEmpty()) mlKit.id else "${mlKit.id}+${ppEngine.id}",
                        reason = when {
                            failures.isNotEmpty() -> "ML Kit results retained; PP-OCR attempted missing-region recovery with fallback."
                            ppBlocks.isEmpty() -> "ML Kit completed; PP-OCR found no additional uncovered text."
                            else ->
                                "ML Kit completed first; ${ppEngine.id} checked ${mlKitBlocks.size} line(s), ${doubted.size} doubted; " +
                                    "${checked.replaced} read again in their place, ${checked.added} ML Kit had not read."
                        },
                        elapsedMs = SystemClock.elapsedRealtime() - started,
                        mlKitBlocks = mlKitBlocks.size,
                        ppOcrBlocks = ppBlocks.size,
                        calls = 1,
                        failures = failures.toList(),
                    ),
                )
                return combined
            }
        } else {
            failures += "ML Kit was previously marked unavailable for this process."
        }

        val ppEngine = selectPaddleEngine(sourceLanguage, emptyList())
        val ppBlocks = runRecoverableOcr(
            action = { ppEngine.recognise(bitmap, sourceLanguage) },
            onFailure = { error ->
                failures += "PP-OCR full-page fallback: ${error.message ?: error.javaClass.simpleName}"
                recordDecision(
                    Decision(
                        engineId = "none",
                        reason = "ML Kit unavailable and PP-OCR full-page recognition failed.",
                        elapsedMs = SystemClock.elapsedRealtime() - started,
                        mlKitBlocks = 0,
                        ppOcrBlocks = 0,
                        calls = 1,
                        failures = failures.toList(),
                    ),
                )
                throw PageTranslationException(failures.joinToString("; "), error)
            },
        )

        recordDecision(
            Decision(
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
            ),
        )
        return ppBlocks
    }

    /**
     * Recover only from expected engine/runtime failures. Fatal VM errors and assertion failures
     * must escape instead of being converted into an apparently valid empty OCR result.
     */
    private suspend fun <T> runRecoverableOcr(
        action: suspend () -> T,
        onFailure: suspend (Throwable) -> T,
    ): T = try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        onFailure(error)
    } catch (error: LinkageError) {
        onFailure(error)
    }

    private fun selectPaddleEngine(
        sourceLanguage: String,
        mlKitBlocks: List<TextBlock>,
    ): UncoveredOcrEngine {
        return if (OcrLanguageProfiles.prefersManga(sourceLanguage, mlKitBlocks)) paddleManga else paddleV5
    }

    private fun isRecogniserClosed(error: Exception): Boolean =
        generateSequence(error as Throwable?) { it.cause }
            .any { it.javaClass.simpleName.contains("RecogniserClosed", ignoreCase = true) }

    private fun isOptionalModuleMissing(error: Exception): Boolean =
        generateSequence(error as Throwable?) { it.cause }
            .any { it.message?.contains("optional module", ignoreCase = true) == true }
}

// KMK -->
/** ML Kit lines that PP-OCR reads again, and how its readings are put back among them. */
internal object DoubtedReading {
    /** PP-OCR's reading takes a doubted line's place only at this confidence. */
    private const val REPLACE_CONFIDENCE = 0.50f

    /** PP-OCR's reading of a place ML Kit left empty is added at this confidence. */
    private const val ADD_CONFIDENCE = 0.40f

    private const val STRAY_SYMBOLS = "$&@#%^*=+<>|~`_{}[]\\/"

    class Merged(val lines: List<TextBlock>, val replaced: Int, val added: Int)

    fun isDoubted(line: TextBlock, language: String): Boolean {
        // Ascent's confidence floors are script-specific: Latin confidence alone never triggers a second read.
        if (UncertainTextDetector.reasons(line, language).isNotEmpty()) return true
        val text = line.text
        if (text.isBlank() || text.any { it.code >= 0x250 }) return false
        val compact = text.filterNot(Char::isWhitespace)
        // Re-read short numeric-only strings, even at high ML Kit confidence. Never rewrite them.
        if (compact.length in 1..2 && compact.all(Char::isDigit)) return true
        val script = UncertainTextDetector.scriptOf(line, language)
        if (script != Script.LATIN && script != Script.OTHER) return false
        val visibleCharacters = text.count { !it.isWhitespace() }
        val symbols = text.count { it in STRAY_SYMBOLS }
        return visibleCharacters > 0 && symbols > 0 && symbols * 4 >= visibleCharacters
    }

    /** Whether two boxes cover the same place: the overlap is at least half of the smaller one. */
    fun samePlace(a: Rect, b: Rect): Boolean {
        val w = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
        val h = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
        val smaller = minOf(a.width().toLong() * a.height(), b.width().toLong() * b.height()).coerceAtLeast(1)
        return w.toLong() * h * 2 >= smaller
    }

    fun merge(confident: List<TextBlock>, doubted: List<TextBlock>, pp: List<TextBlock>): Merged {
        val kept = ArrayList(doubted)
        val result = ArrayList<TextBlock>(confident)
        var replaced = 0
        var added = 0
        for (line in pp) {
            val conf = line.confidence?.takeIf { it.isFinite() } ?: ADD_CONFIDENCE
            // Never repeat a place a confident ML Kit line already covers.
            if (confident.any { samePlace(it.box, line.box) }) continue
            val overlapped = kept.filter { samePlace(it.box, line.box) }
            if (overlapped.isEmpty()) {
                if (conf >= ADD_CONFIDENCE) {
                    result += line
                    added++
                }
            } else if (conf >= REPLACE_CONFIDENCE) {
                kept.removeAll(overlapped.toSet())
                result += line
                replaced++
            }
        }
        result.addAll(kept)
        return Merged(result, replaced, added)
    }
}
// KMK <--
