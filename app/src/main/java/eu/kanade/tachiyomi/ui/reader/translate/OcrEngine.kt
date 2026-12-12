package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface OcrEngine {
    /** Identifier and version, part of the cache key. */
    val id: String

    /** Recognise the text blocks of [bitmap]. [sourceLanguage] may be [TranslationLanguages.AUTO]. */
    suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock>
}

/** Structured measurements for one ONNX OCR model invocation. */
data class OcrRunDiagnostics(
    val engineId: String,
    val profile: String,
    val language: String,
    val detectorRepository: String,
    val recogniserRepository: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val modelLoadMs: Long,
    val detectorMs: Long,
    val recogniserMs: Long,
    val detectedBoxes: Int,
    val recogniserBoxes: Int,
    val recognisedBlocks: Int,
    val partialPass: Boolean,
) {
    fun asReportLine(): String =
        "profile=$profile lang=$language detector=$detectorRepository recogniser=$recogniserRepository " +
            "size=${imageWidth}x$imageHeight model_load=${modelLoadMs}ms detector=${detectorMs}ms " +
            "recogniser=${recogniserMs}ms boxes=$detectedBoxes recognised_boxes=$recogniserBoxes " +
            "blocks=$recognisedBlocks partial=$partialPass"
}

/**
 * Optional second pass used by mixed-engine OCR: recognise only detected regions not already
 * covered by [alreadyRead]. A null result means the partial pass could not run; an empty list
 * means it ran and there was no additional text to read.
 */
interface UncoveredOcrEngine : OcrEngine {
    suspend fun recogniseUncovered(
        bitmap: Bitmap,
        sourceLanguage: String,
        alreadyRead: List<TextBlock>,
    ): List<TextBlock>?
}

/**
 * Carries model/timing reports with the page coroutine instead of sharing mutable "last result"
 * state across concurrent lookahead pages.
 */
class OcrRunDiagnosticsCollector : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<OcrRunDiagnosticsCollector>

    private val entries = ArrayList<OcrRunDiagnostics>()

    fun add(entry: OcrRunDiagnostics) {
        synchronized(entries) { entries += entry }
    }

    fun snapshot(): List<OcrRunDiagnostics> = synchronized(entries) { entries.toList() }
}

/**
 * On-device OCR using Google ML Kit's Latin, Japanese, Chinese and Korean recogniser clients.
 * Play-services module availability is handled by the ML Kit runtime; this is separate from the
 * app-managed PP-OCR model files downloaded into private storage.
 */
class MlKitOcrEngine : OcrEngine {

    override val id = "mlkit-16.0.1-multiscript-best-per-place-v6-geometry" // KMK: outline and angle kept

    private val recognisers = HashMap<Script, TextRecognizer>()

    private fun recogniser(script: Script): TextRecognizer = synchronized(recognisers) {
        recognisers.getOrPut(script) {
            when (script) {
                Script.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                Script.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
                Script.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            }
        }
    }

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        // OCR discovery is independent from the translation source-language setting.
        // A missing optional ML Kit script module must not discard successful results from
        // the other recognisers (for example, missing Korean must not discard Latin text).
        val candidates = ArrayList<ScriptReading>()
        val failures = ArrayList<Throwable>()
        // KMK -->
        // A known source language needs only its own recogniser; four passes over a tall strip took seconds each.
        val scripts = when (sourceLanguage) {
            "ja" -> listOf(Script.JAPANESE)
            "ko" -> listOf(Script.KOREAN)
            "zh" -> listOf(Script.CHINESE)
            "en", "fr", "de", "es", "pt", "it", "tr", "id", "vi" -> listOf(Script.LATIN)
            else -> listOf(Script.LATIN, Script.JAPANESE, Script.KOREAN, Script.CHINESE)
        }
        // KMK <--
        for (script in scripts) {
            try {
                candidates += read(bitmap, script).map { ScriptReading(script, it) }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                failures += error
            } catch (error: LinkageError) {
                failures += error
            }
        }
        if (candidates.isEmpty() && failures.isNotEmpty()) {
            val first = failures.first()
            throw PageTranslationException(
                "All available ML Kit script recognisers failed: " +
                    failures.joinToString { it.message ?: it.javaClass.simpleName },
                first,
            )
        }
        // KMK: the recognisers read the same lettering differently; keep only the best reading of each place.
        return PaddleOcrMath.orderBlocks(OcrReadingSelector.select(candidates, sourceLanguage))
    }

    /**
     * Script-aware confidence score. Counting only matching code points avoids treating
     * Latin-looking OCR noise as proof that a CJK recogniser is unnecessary.
     */
    private fun score(blocks: List<TextBlock>, script: Script): Float {
        if (blocks.isEmpty()) return 0f
        val matchingChars = blocks.sumOf { block ->
            if (ScriptDetector.detect(block.text) == script) block.text.length else 0
        }
        if (matchingChars == 0) return 0f
        val confidence = blocks.mapNotNull { it.confidence?.takeIf(Float::isFinite) }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0.5f
        val verticalBonus = if (script == Script.CHINESE || script == Script.JAPANESE) {
            blocks.count { it.box.height() >= 24 && it.box.height() > it.box.width() * 1.2f } * 1.5f
        } else 0f
        return matchingChars + confidence * 0.5f + verticalBonus
    }

    private suspend fun read(bitmap: Bitmap, script: Script): List<TextBlock> {
        val result = recogniser(script).process(InputImage.fromBitmap(bitmap, 0)).await()
        val blocks = result.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val box: Rect = line.boundingBox ?: return@mapNotNull null
                // Preserve ML Kit's native confidence for adaptive recovery of stylised lettering.
                val text = line.text.trim()
                if (text.isEmpty() || text.none { it.isLetterOrDigit() }) {
                    null
                } else {
                    val confidence = line.confidence.takeIf { it.isFinite() && it in 0f..1f }
                    // KMK -->
                    // The exact outline and slope are kept from this single OCR pass.
                    val corners = line.cornerPoints?.takeIf { it.size == 4 }
                        ?.flatMap { listOf(it.x.toFloat(), it.y.toFloat()) }
                        .orEmpty()
                    TextBlock(
                        Rect(box),
                        text,
                        confidence = confidence,
                        angle = TextGeometry.angleOf(corners),
                        corners = corners,
                    )
                    // KMK <--
                }
            }
        }
        return PaddleOcrMath.orderBlocks(blocks)
    }

    fun close() {
        synchronized(recognisers) {
            recognisers.values.forEach { it.close() }
            recognisers.clear()
        }
    }
}

private suspend fun Task<Text>.await(): Text = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(PageTranslationException("OCR failed: ${it.message}", it)) }
    addOnCanceledListener { cont.cancel() }
}
