package eu.kanade.tachiyomi.ui.reader.translate

import com.google.android.gms.tasks.Task
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Per-block language identification and translation-language allow-list.
 * OCR results are retained independently; this class only decides which blocks may be translated.
 */
internal object TranslationLanguageGate {

    private val identifier by lazy {
        LanguageIdentification.getClient(
            LanguageIdentificationOptions.Builder()
                .setConfidenceThreshold(0.25f)
                .build(),
        )
    }

    private data class Detection(val language: String, val confidence: Float)

    suspend fun assign(
        blocks: List<TextBlock>,
        primaryLanguage: String,
        stage: Int,
        secondaryLanguage: String,
        tertiaryLanguage: String,
    ): Map<Int, String> {
        if (blocks.isEmpty()) return emptyMap()
        val allowArabicFallback = primaryLanguage == "ar" || secondaryLanguage == "ar" || tertiaryLanguage == "ar"
        val detections = blocks.map { detect(it.text, allowArabicFallback) }
        // Individually short English fragments often fall below ML Kit language-ID confidence.
        // Identify their combined Latin context once, then use it only for otherwise-unidentified
        // Latin blocks; this does not override a confidently detected language on any block.
        val latinContext = latinContextText(blocks.map { it.text })
        val latinContextLetters = latinContext.count(Char::isLetter)
        val hasLatinDetection = detections.any { it?.language in LATIN_LANGUAGES }
        val contextDetection = if (
            primaryLanguage == TranslationLanguages.AUTO &&
            !hasLatinDetection &&
            latinContextLetters >= 8
        ) {
            detect(latinContext, allowArabicFallback)
        } else {
            null
        }
        val weights = linkedMapOf<String, Double>()
        detections.forEachIndexed { index, detection ->
            if (detection != null) {
                val letters = blocks[index].text.count(Char::isLetter).coerceAtLeast(1)
                weights[detection.language] = (weights[detection.language] ?: 0.0) + letters * detection.confidence
            }
        }
        if (contextDetection != null) {
            weights[contextDetection.language] =
                (weights[contextDetection.language] ?: 0.0) + latinContextLetters * contextDetection.confidence
        }
        val allowed = selectAllowedLanguages(
            weights = weights,
            primaryLanguage = primaryLanguage,
            stage = stage,
            secondaryLanguage = secondaryLanguage,
            tertiaryLanguage = tertiaryLanguage,
        )
        // KMK: short lettering is often unidentified or taken for a neighbouring language; do not lose it.
        return assignAllowed(blocks.map { it.text }, detections.map { it?.language }, allowed)
    }

    private fun isLatinDialogueFragment(text: String): Boolean {
        val letters = text.filter(Char::isLetter)
        if (letters.isEmpty()) return false
        if (letters.any { Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }) return false
        return text.all { it.isLetter() || it.isWhitespace() || it in "'’.,!?-:" }
    }

    internal fun latinContextText(texts: List<String>): String =
        texts.asSequence()
            .filter(::isLatinDialogueFragment)
            .map { it.trim() }
            .filter { token ->
                token.count(Char::isLetter) >= 2 ||
                    token.equals("i", ignoreCase = true) ||
                    token.equals("a", ignoreCase = true) ||
                    token.equals("n", ignoreCase = true)
            }
            .joinToString(" ")

    // KMK -->
    internal fun assignAllowed(texts: List<String>, detected: List<String?>, allowed: Set<String>): Map<Int, String> {
        val latinFallback = allowed.firstOrNull { it in LATIN_LANGUAGES }
        return texts.indices.mapNotNull { index ->
            val language = detected[index]
            val token = texts[index].trim()
            val letters = token.count(Char::isLetter)
            val latinFragment = isLatinDialogueFragment(token)
            val commonSingleLetter = token.equals("i", ignoreCase = true) ||
                token.equals("a", ignoreCase = true) ||
                token.equals("n", ignoreCase = true)
            // Ignore arbitrary isolated Latin glyphs, but preserve common dialogue tokens.
            if (latinFragment && letters == 1 && !commonSingleLetter) return@mapNotNull null
            if (language != null && language in allowed) return@mapNotNull index to language
            val doubtful = language == null || (language in LATIN_LANGUAGES && letters <= SHORT_TEXT_LETTERS)
            if (latinFallback != null && doubtful && latinFragment && (letters >= 2 || commonSingleLetter)) {
                index to latinFallback
            } else {
                null
            }
        }.toMap()
    }
    // KMK <--

    private suspend fun detect(text: String, allowArabicFallback: Boolean): Detection? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        when (ScriptDetector.detect(clean)) {
            Script.JAPANESE -> return Detection("ja", 0.72f)
            Script.KOREAN -> return Detection("ko", 0.72f)
            Script.CHINESE -> return Detection("zh", 0.68f)
            else -> Unit
        }
        val identified = runCatching { identifier.identifyPossibleLanguages(clean).await() }.getOrNull()
        val best = identified?.asSequence()
            ?.filter { it.languageTag != "und" && it.confidence.isFinite() && it.confidence >= MIN_CONFIDENCE }
            ?.firstOrNull()
        if (best != null) {
            val language = normaliseLanguage(best.languageTag)
            return if (TranslationLanguages.all.any { it.first == language }) Detection(language, best.confidence) else null
        }
        if (ScriptDetector.detect(clean) == Script.ARABIC && allowArabicFallback) return Detection("ar", 0.55f)
        return null
    }

    internal fun selectAllowedLanguages(
        weights: Map<String, Double>,
        primaryLanguage: String,
        stage: Int,
        secondaryLanguage: String,
        tertiaryLanguage: String,
    ): Set<String> {
        val ranked = weights.entries.sortedByDescending { it.value }.map { it.key }
        val primary = if (primaryLanguage == TranslationLanguages.AUTO) ranked.firstOrNull() else primaryLanguage
        if (primary.isNullOrBlank()) return emptySet()
        val selected = linkedSetOf(primary)
        if (stage >= 2) addLanguage(selected, ranked, secondaryLanguage)
        if (stage >= 3) addLanguage(selected, ranked, tertiaryLanguage)
        return selected
    }

    private fun addLanguage(selected: MutableSet<String>, ranked: List<String>, requested: String) {
        val next = if (requested == TranslationLanguages.AUTO) ranked.firstOrNull { it !in selected } else requested
        if (!next.isNullOrBlank() && next !in selected) selected += next
    }

    private fun normaliseLanguage(tag: String): String = when (val code = tag.lowercase().substringBefore('-')) {
        "iw" -> "he"
        "in" -> "id"
        else -> code
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
        addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    private const val MIN_CONFIDENCE = 0.35f

    // KMK -->
    private const val SHORT_TEXT_LETTERS = 14
    private val LATIN_LANGUAGES = setOf(
        "en", "fr", "es", "de", "it", "pt", "nl", "pl", "tr", "id", "vi", "ro", "cs", "sv", "hu", "ms", "fi", "da", "no",
    )
    // KMK <--
}
