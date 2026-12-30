package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentPaddleResourceRepository
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentPaddlePageRecognizer
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrLanguageResolver
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentDetectorPolygonFilter
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentK2kTextValidator
import kotlinx.coroutines.CancellationException

/**
 * Connects the ported Ascent Paddle detector/recognizer to Shinpo's existing UncoveredOcrEngine API.
 *
 * The existing Paddle engine stays as a compatibility fallback while the Ascent model group is
 * downloading, when a language has no matching Ascent model, or when ONNX cannot initialize.
 */
internal class AscentPaddleOcrEngine(
    private val resources: AscentPaddleResourceRepository,
    private val fallback: UncoveredOcrEngine,
) : UncoveredOcrEngine {

    override val id = "ascent-b2k-onnx-h2k-source-geometry-v1+fallback-${fallback.id}"

    override suspend fun prefetchModels(sourceLanguage: String) {
        val language = AscentOcrLanguageResolver.resolve(sourceLanguage)
        if (language == null) {
            fallback.prefetchModels(sourceLanguage)
        } else {
            resources.requestModels(language)
        }
    }

    override suspend fun warm(sourceLanguage: String) {
        val language = AscentOcrLanguageResolver.resolve(sourceLanguage)
        if (language == null || resources.resourcesForLanguage(language, quickAllowed = true) == null) {
            fallback.warm(sourceLanguage)
        }
    }

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        val language = AscentOcrLanguageResolver.resolve(sourceLanguage)
        if (language == null) return fallback.recognise(bitmap, sourceLanguage)

        return try {
            val result = recognizeAscent(
                bitmap = bitmap,
                language = language,
                alreadyRead = emptyList(),
            ) ?: return fallback.recognise(bitmap, sourceLanguage)

            if (result.isEmpty()) fallback.recognise(bitmap, sourceLanguage) else result
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fallback.recognise(bitmap, sourceLanguage)
        } catch (error: LinkageError) {
            fallback.recognise(bitmap, sourceLanguage)
        }
    }

    override suspend fun recogniseUncovered(
        bitmap: Bitmap,
        sourceLanguage: String,
        alreadyRead: List<TextBlock>,
    ): List<TextBlock>? {
        val language = AscentOcrLanguageResolver.resolve(sourceLanguage, alreadyRead.map { it.text })
            ?: return fallback.recogniseUncovered(bitmap, sourceLanguage, alreadyRead)

        return try {
            recognizeAscent(bitmap, language, alreadyRead)
                ?: fallback.recogniseUncovered(bitmap, sourceLanguage, alreadyRead)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fallback.recogniseUncovered(bitmap, sourceLanguage, alreadyRead)
        } catch (error: LinkageError) {
            fallback.recogniseUncovered(bitmap, sourceLanguage, alreadyRead)
        }
    }

    private suspend fun recognizeAscent(
        bitmap: Bitmap,
        language: AscentOcrModelRegistry.Language,
        alreadyRead: List<TextBlock>,
    ): List<TextBlock>? {
        val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            null
        }
        val source = readable ?: bitmap
        try {
            val width = source.width
            val height = source.height
            if (width <= 0 || height <= 0) return emptyList()
            val pixelCount = Math.multiplyExact(width, height)
            val pixels = IntArray(pixelCount)
            source.getPixels(pixels, 0, width, 0, 0, width, height)

            val covered = alreadyRead.map { it.box }
            val recognizer: AscentPaddlePageRecognizer = resources.pageRecognizer(
                quickAllowed = true,
                isValidText = AscentK2kTextValidator::isValid,
                acceptBounds = { bounds ->
                    val candidate = Rect(bounds.left, bounds.top, bounds.right, bounds.bottom)
                    covered.none { existing -> DoubtedReading.samePlace(existing, candidate) }
                },
            )
            val page = recognizer.recognize(pixels, width, height, language) ?: return null
            return page.texts.mapIndexedNotNull { index, detected ->
                val xs = IntArray(4) { detected.quadrilateral[it * 2] }
                val ys = IntArray(4) { detected.quadrilateral[it * 2 + 1] }
                val left = xs.minOrNull() ?: return@mapIndexedNotNull null
                val top = ys.minOrNull() ?: return@mapIndexedNotNull null
                val right = xs.maxOrNull() ?: return@mapIndexedNotNull null
                val bottom = ys.maxOrNull() ?: return@mapIndexedNotNull null
                if (right <= left || bottom <= top || detected.text.isBlank()) return@mapIndexedNotNull null

                val corners = detected.quadrilateral.map(Int::toFloat)
                TextBlock(
                    box = Rect(left, top, right, bottom),
                    text = detected.text,
                    id = "ascent:$left:$top:$right:$bottom:$index",
                    readingOrder = index,
                    verticalSource = detected.region.alreadyRotated,
                    confidence = detected.confidence.takeIf { it.isFinite() && it in 0f..1f },
                    angle = TextGeometry.angleOf(corners),
                    corners = corners,
                )
            }.let(PaddleOcrMath::orderBlocks)
        } finally {
            if (readable != null && !readable.isRecycled) readable.recycle()
        }
    }
}

