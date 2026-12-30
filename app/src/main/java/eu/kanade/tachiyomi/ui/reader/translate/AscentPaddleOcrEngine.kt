package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Bitmap
import android.graphics.Rect
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentPaddleResourceRepository
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentPaddlePageRecognizer
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentDetectorPolygonFilter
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
        if (language == null || resources.resourcesForLanguage(language, quickAllowed = false) == null) {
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
        val language = AscentOcrLanguageResolver.resolve(sourceLanguage, alreadyRead)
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
                quickAllowed = false,
                isValidText = { it.isNotBlank() },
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

/**
 * Maps application BCP-47 language tags and observed script evidence onto Ascent's actual a9i
 * language enum. AUTO is resolved only when the page or ML Kit results provide script evidence.
 */
internal object AscentOcrLanguageResolver {

    private val latinLanguages = setOf(
        "af", "az", "bs", "ca", "cs", "cy", "da", "de", "en", "es", "et", "eu", "fi", "fr",
        "ga", "gl", "hr", "hu", "id", "is", "it", "la", "lt", "lv", "mi", "ms", "mt", "nl",
        "no", "oc", "pl", "pt", "ro", "sk", "sl", "sq", "sv", "sw", "tl", "tr", "uz", "vi",
    )

    fun resolve(
        language: String,
        evidence: List<TextBlock> = emptyList(),
    ): AscentOcrModelRegistry.Language? {
        val normalized = language.trim().replace('_', '-')
        val parts = normalized.split('-').filter(String::isNotBlank)
        val code = parts.firstOrNull()?.lowercase().orEmpty()
        val script = parts.firstOrNull { it.length == 4 }?.lowercase()

        val fromScript = when (script) {
            "latn" -> AscentOcrModelRegistry.Language.LATIN
            "hans", "hant", "hani" -> AscentOcrModelRegistry.Language.CHINESE
            "jpan" -> AscentOcrModelRegistry.Language.JAPANESE
            "kore" -> AscentOcrModelRegistry.Language.KOREAN
            "cyrl" -> AscentOcrModelRegistry.Language.CYRILLIC
            "grek" -> AscentOcrModelRegistry.Language.GREEK
            "arab" -> AscentOcrModelRegistry.Language.ARABIC
            "deva" -> AscentOcrModelRegistry.Language.DEVANAGARI
            "thai" -> AscentOcrModelRegistry.Language.THAI
            "taml" -> AscentOcrModelRegistry.Language.TAMIL
            "telu" -> AscentOcrModelRegistry.Language.TELUGU
            else -> null
        }
        if (fromScript != null) return fromScript

        val fromLanguage = when (code) {
            "ja", "jpn" -> AscentOcrModelRegistry.Language.JAPANESE
            "zh", "cmn", "yue", "ch" -> AscentOcrModelRegistry.Language.CHINESE
            "ko", "kor" -> AscentOcrModelRegistry.Language.KOREAN
            "ru", "uk", "be", "bg", "mk", "mn", "kk", "ky", "tg", "tt", "ba", "cv" ->
                AscentOcrModelRegistry.Language.CYRILLIC
            "el", "ell", "gre" -> AscentOcrModelRegistry.Language.GREEK
            "ar", "ara", "fa", "ur", "ps", "ug", "sd", "bal" ->
                AscentOcrModelRegistry.Language.ARABIC
            "hi", "hin", "mr", "ne", "sa" -> AscentOcrModelRegistry.Language.DEVANAGARI
            "th", "tha" -> AscentOcrModelRegistry.Language.THAI
            "ta", "tam" -> AscentOcrModelRegistry.Language.TAMIL
            "te", "tel" -> AscentOcrModelRegistry.Language.TELUGU
            in latinLanguages -> AscentOcrModelRegistry.Language.LATIN
            else -> null
        }
        if (fromLanguage != null) return fromLanguage
        return resolveEvidence(evidence)
    }

    private fun resolveEvidence(blocks: List<TextBlock>): AscentOcrModelRegistry.Language? {
        val counts = HashMap<Character.UnicodeScript, Int>()
        blocks.asSequence().flatMap { it.text.asSequence() }.forEach { character ->
            if (character.isLetter()) {
                val script = Character.UnicodeScript.of(character.code)
                counts[script] = (counts[script] ?: 0) + 1
            }
        }
        fun count(script: Character.UnicodeScript) = counts[script] ?: 0

        return when {
            count(Character.UnicodeScript.HIRAGANA) + count(Character.UnicodeScript.KATAKANA) > 0 ->
                AscentOcrModelRegistry.Language.JAPANESE
            count(Character.UnicodeScript.HANGUL) > 0 -> AscentOcrModelRegistry.Language.KOREAN
            count(Character.UnicodeScript.HAN) > 0 -> AscentOcrModelRegistry.Language.CHINESE
            count(Character.UnicodeScript.CYRILLIC) > 0 -> AscentOcrModelRegistry.Language.CYRILLIC
            count(Character.UnicodeScript.GREEK) > 0 -> AscentOcrModelRegistry.Language.GREEK
            count(Character.UnicodeScript.ARABIC) > 0 -> AscentOcrModelRegistry.Language.ARABIC
            count(Character.UnicodeScript.DEVANAGARI) > 0 -> AscentOcrModelRegistry.Language.DEVANAGARI
            count(Character.UnicodeScript.THAI) > 0 -> AscentOcrModelRegistry.Language.THAI
            count(Character.UnicodeScript.TAMIL) > 0 -> AscentOcrModelRegistry.Language.TAMIL
            count(Character.UnicodeScript.TELUGU) > 0 -> AscentOcrModelRegistry.Language.TELUGU
            count(Character.UnicodeScript.LATIN) > 0 -> AscentOcrModelRegistry.Language.LATIN
            else -> null
        }
    }
}
