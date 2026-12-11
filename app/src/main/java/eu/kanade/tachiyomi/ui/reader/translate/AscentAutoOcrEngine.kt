package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Ascent-style OCR orchestration based on the observed controller and recogniser manager:
 * - supported ML Kit scripts are attempted first;
 * - PP-OCR detects the page and recognises only detector boxes not already covered by ML Kit;
 * - scripts not supported by the packaged ML Kit recognisers go directly to their PP-OCR model;
 * - ML Kit's empty result is not treated as a runtime failure;
 * - process-wide ML Kit failure is distinct from an optional-module cooldown and a closed recogniser.
 *
 * The language-to-model registry is the app's validated PP-OCR catalogue. Checkmate does not
 * include the missing private Ascent script registry class, so this does not claim to reproduce
 * undocumented private repository identifiers.
 */
class AscentAutoOcrEngine(
    private val mlKit: OcrEngine,
    private val paddleV5: ResidualOcrEngine,
    private val quickPaddle: ResidualOcrEngine? = null,
    private val quickFirstEnabled: () -> Boolean = { false },
) : OcrEngine {
    override val id = "ascent-residual-mlkit-first-ppocr-script-r2"

    data class Decision(
        val engineId: String,
        val reason: String,
        val elapsedMs: Long,
        val mlKitBlocks: Int,
        val paddleResidualBlocks: Int,
        val totalBlocks: Int,
        val failures: List<String>,
        val modelId: String? = null,
        val modelStatus: String = "not-loaded",
        val quickBlocks: Int = 0,
        val quickModelId: String? = null,
    ) {
        fun diagnostic(): String =
            "autoEngine=$engineId model=${modelId ?: "n/a"} modelState=$modelStatus quickModel=${quickModelId ?: "off"} quickBlocks=$quickBlocks reason=$reason mlkit=$mlKitBlocks ppResidual=$paddleResidualBlocks total=$totalBlocks elapsed=${elapsedMs}ms" +
                if (failures.isEmpty()) "" else " failures=${failures.joinToString(" | ")}"
    }

    private val _decisions = MutableStateFlow<Decision?>(null)
    val decisions: StateFlow<Decision?> = _decisions
    val lastDecision: Decision? get() = _decisions.value

    private fun recordDecision(decision: Decision) {
        _decisions.value = decision
    }

    @Volatile
    private var mlKitMarkedUnavailable = false

    @Volatile
    private var optionalModuleRetryAtMs = 0L

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val started = SystemClock.elapsedRealtime()
        val failures = mutableListOf<String>()
        recordDecision(
            Decision(
                engineId = "auto",
                reason = "OCR is running; engine/model selection is being resolved.",
                elapsedMs = 0,
                mlKitBlocks = 0,
                paddleResidualBlocks = 0,
                totalBlocks = 0,
                failures = emptyList(),
                modelId = paddleV5.activeRecognizerRepository,
                modelStatus = paddleV5.modelAvailability,
            ),
        )

        val mlKitAllowed = ScriptDetector.isMlKitCompatible(sourceLanguage)
        val now = SystemClock.elapsedRealtime()
        if (!mlKitAllowed || mlKitMarkedUnavailable || now < optionalModuleRetryAtMs) {
            val reason = when {
                !mlKitAllowed -> "The requested script has no matching bundled ML Kit recogniser; use its language-specific PP-OCR model."
                mlKitMarkedUnavailable -> "ML Kit was marked unavailable after a non-transient runtime failure."
                else -> "ML Kit optional module is in its retry cooldown; use PP-OCR for this page."
            }
            if (now < optionalModuleRetryAtMs) failures += "ML Kit optional-module cooldown active"
            return recogniseFullPaddle(bitmap, sourceLanguage, started, reason, failures)
        }

        val mlKitBlocks = try {
            mlKit.recognise(bitmap, sourceLanguage)
        } catch (error: CancellationException) {
            throw error
        } catch (error: OutOfMemoryError) {
            throw error
        } catch (error: LinkageError) {
            mlKitMarkedUnavailable = true
            failures += "ML Kit linkage/runtime failure: ${error.message ?: error.javaClass.simpleName}"
            return recogniseFullPaddle(bitmap, sourceLanguage, started, "ML Kit runtime unavailable; switched to full PP-OCR.", failures)
        } catch (error: Exception) {
            when {
                isRecogniserClosed(error) -> {
                    // A closed recogniser is a transient lifecycle state, not proof that
                    // ML Kit is absent from this build. Keep it distinct in diagnostics.
                    failures += "ML Kit recogniser was closed: ${error.message ?: error.javaClass.simpleName}"
                    return recogniseFullPaddle(bitmap, sourceLanguage, started, "ML Kit recogniser closed; PP-OCR handled this page without disabling ML Kit.", failures)
                }
                isOptionalModuleFailure(error) -> {
                    optionalModuleRetryAtMs = SystemClock.elapsedRealtime() + OPTIONAL_MODULE_RETRY_MS
                    failures += "ML Kit optional module unavailable; temporary retry scheduled."
                    return recogniseFullPaddle(bitmap, sourceLanguage, started, "Optional ML Kit module unavailable; PP-OCR handled this page.", failures)
                }
                else -> {
                    mlKitMarkedUnavailable = true
                    failures += "ML Kit marked unavailable: ${error.message ?: error.javaClass.simpleName}"
                    return recogniseFullPaddle(bitmap, sourceLanguage, started, "ML Kit failed and was marked unavailable; switched to PP-OCR.", failures)
                }
            }
        }

        optionalModuleRetryAtMs = 0L
        val quick = runQuickPass(bitmap, sourceLanguage, mlKitBlocks, failures)
        val coveredByPrimary = PaddleOcrMath.orderBlocks(mlKitBlocks + quick.first)
        val residual = try {
            paddleV5.recogniseUncovered(bitmap, sourceLanguage, coveredByPrimary)
        } catch (error: CancellationException) {
            throw error
        } catch (error: OutOfMemoryError) {
            throw error
        } catch (error: LinkageError) {
            failures += "PP-OCR residual runtime failure: ${error.message ?: error.javaClass.simpleName}"
            if (coveredByPrimary.isEmpty()) throw IllegalStateException(failures.joinToString("; "), error)
            emptyList()
        } catch (error: Exception) {
            failures += "PP-OCR residual pass failed: ${error.message ?: error.javaClass.simpleName}"
            if (coveredByPrimary.isEmpty()) throw IllegalStateException(failures.joinToString("; "), error)
            emptyList()
        }

        val merged = PaddleOcrMath.orderBlocks(coveredByPrimary + residual)
        recordDecision(
            Decision(
                engineId = when {
                    quick.first.isNotEmpty() && residual.isNotEmpty() -> "${mlKit.id}+${quickPaddle?.id}+${paddleV5.id}(quick+residual)"
                    quick.first.isNotEmpty() -> "${mlKit.id}+${quickPaddle?.id}(quick)"
                    residual.isNotEmpty() -> "${mlKit.id}+${paddleV5.id}(residual)"
                    mlKitBlocks.isNotEmpty() -> mlKit.id
                    else -> "none"
                },
                reason = when {
                    quick.first.isNotEmpty() && residual.isNotEmpty() ->
                        "ML Kit ran first; the quick recogniser recovered missed English boxes and the main language recogniser completed remaining residual boxes."
                    quick.first.isNotEmpty() ->
                        "ML Kit ran first; the quick recogniser recovered uncovered boxes. No additional main-model residuals remained."
                    residual.isNotEmpty() -> "ML Kit readings retained; PP-OCR read only detector boxes not covered by ML Kit."
                    mlKitBlocks.isNotEmpty() -> "ML Kit completed; PP-OCR found no uncovered detector boxes."
                    else -> "Neither recogniser returned usable text."
                },
                elapsedMs = SystemClock.elapsedRealtime() - started,
                mlKitBlocks = mlKitBlocks.size,
                paddleResidualBlocks = residual.size + quick.first.size,
                totalBlocks = merged.size,
                failures = failures.toList(),
                modelId = paddleV5.activeRecognizerRepository,
                modelStatus = paddleV5.modelAvailability,
                quickBlocks = quick.first.size,
                quickModelId = if (quick.first.isEmpty()) null else quickPaddle?.activeRecognizerRepository,
            ),
        )
        return merged
    }

    private suspend fun recogniseFullPaddle(
        bitmap: Bitmap,
        language: String,
        started: Long,
        reason: String,
        failures: MutableList<String>,
    ): List<TextBlock> {
        val quick = runQuickPass(bitmap, language, emptyList(), failures)
        val main = try {
            if (quick.first.isEmpty()) paddleV5.recognise(bitmap, language)
            else paddleV5.recogniseUncovered(bitmap, language, quick.first)
        } catch (error: CancellationException) {
            throw error
        } catch (error: OutOfMemoryError) {
            throw error
        } catch (error: Exception) {
            failures += "PP-OCR full-page pass failed: ${error.message ?: error.javaClass.simpleName}"
            recordDecision(
                Decision(
                    "none", reason, SystemClock.elapsedRealtime() - started, 0, 0, 0, failures.toList(),
                    paddleV5.activeRecognizerRepository, paddleV5.modelAvailability,
                    quick.first.size, if (quick.first.isEmpty()) null else quickPaddle?.activeRecognizerRepository,
                ),
            )
            throw IllegalStateException(failures.joinToString("; "), error)
        }
        val result = PaddleOcrMath.orderBlocks(quick.first + main)
        recordDecision(
            Decision(
                engineId = when {
                    quick.first.isNotEmpty() && main.isNotEmpty() -> "${quickPaddle?.id}+${paddleV5.id}(quick+main)"
                    quick.first.isNotEmpty() -> quickPaddle?.id ?: paddleV5.id
                    result.isNotEmpty() -> paddleV5.id
                    else -> "none"
                },
                reason = if (quick.first.isNotEmpty()) {
                    "$reason Quick recogniser ran first; the main language recogniser then read uncovered detector boxes."
                } else if (result.isEmpty()) {
                    "$reason PP-OCR found no valid text."
                } else {
                    reason
                },
                elapsedMs = SystemClock.elapsedRealtime() - started,
                mlKitBlocks = 0,
                paddleResidualBlocks = main.size,
                totalBlocks = result.size,
                failures = failures.toList(),
                modelId = paddleV5.activeRecognizerRepository,
                modelStatus = paddleV5.modelAvailability,
                quickBlocks = quick.first.size,
                quickModelId = if (quick.first.isEmpty()) null else quickPaddle?.activeRecognizerRepository,
            ),
        )
        return result
    }

    /**
     * The app's optional small-first pass mirrors Ascent's "quick" recogniser lifecycle
     * for the default Latin/English script. The private Ascent default-script map is absent
     * from Checkmate, so this uses the packaged PP-OCRv6 Tiny profile only for English,
     * then the language-specific PP-OCRv5 recogniser fills the residual boxes.
     */
    private suspend fun runQuickPass(
        bitmap: Bitmap,
        language: String,
        alreadyRead: List<TextBlock>,
        failures: MutableList<String>,
    ): Pair<List<TextBlock>, String?> {
        val quick = quickPaddle ?: return emptyList<TextBlock>() to null
        if (!quickFirstEnabled() || language.substringBefore('-').lowercase() != "en") {
            return emptyList<TextBlock>() to null
        }
        return try {
            val result = quick.recogniseUncovered(bitmap, language, alreadyRead)
            result to null
        } catch (error: CancellationException) {
            throw error
        } catch (error: OutOfMemoryError) {
            throw error
        } catch (error: Exception) {
            failures += "Quick PP-OCR pass unavailable; main recogniser will handle the page: ${error.message ?: error.javaClass.simpleName}"
            emptyList<TextBlock>() to (error.message ?: error.javaClass.simpleName)
        }
    }

    private fun isRecogniserClosed(error: Throwable): Boolean = error.cause?.let(::isRecogniserClosed) == true ||
        error.javaClass.simpleName.contains("RecogniserClosed", ignoreCase = true) ||
        error.message.orEmpty().contains("recognizer is closed", ignoreCase = true) ||
        error.message.orEmpty().contains("recogniser is closed", ignoreCase = true)

    private fun isOptionalModuleFailure(error: Throwable): Boolean = error.cause?.let(::isOptionalModuleFailure) == true ||
        error.message.orEmpty().contains("optional module", ignoreCase = true)

    private companion object {
        // The Checkmate controller applies a bounded optional-module init timeout; keep
        // retry temporary instead of poisoning the process-wide ML Kit availability flag.
        const val OPTIONAL_MODULE_RETRY_MS = 60_000L
    }
}
