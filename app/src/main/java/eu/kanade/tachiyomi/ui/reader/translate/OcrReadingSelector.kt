package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
internal data class ScriptReading(val recogniser: Script, val block: TextBlock)

/**
 * Several script recognisers see the same page. Where readings of different recognisers cover the
 * same place, only one is kept, so wrong-script noise does not get into the sentence.
 */
internal object OcrReadingSelector {
    private const val SAME_PLACE = 0.6
    private const val RELIABLE = 0.45f
    private const val MIN_SCORE = 0.01f

    fun select(readings: List<ScriptReading>, sourceLanguage: String): List<TextBlock> {
        val wanted = sourceLanguage.takeIf { it != TranslationLanguages.AUTO }?.let(ScriptDetector::forLanguage)
        val kept = ArrayList<ScriptReading>(readings.size)
        readings.map { it to score(it, wanted) }
            .filter { (_, candidateScore) -> candidateScore > 0f }
            .sortedByDescending { it.second }
            .forEach { (candidate, _) ->
                val taken = kept.any {
                    it.recogniser != candidate.recogniser &&
                        AscentSameLine.same(it.block, candidate.block) { covers(it.block, candidate.block) }
                }
                if (!taken) kept.add(candidate)
            }
        return kept.map { it.block }
    }

    private fun score(reading: ScriptReading, wanted: Script?): Float {
        val text = reading.block.text
        val script = ScriptDetector.detect(text)
        val letters = text.count(Char::isLetter)
        if (letters == 0) return 0f
        // ML Kit has no Arabic/Cyrillic/Greek/Devanagari/Thai recogniser in this app.
        // Do not let a Latin-model hallucination cover the real region and block PP-OCR recovery.
        if (script == Script.ARABIC || script == Script.OTHER) return 0f
        // Confidence only ranks readings of the same place; it never removes the only reading of it.
        var score = (reading.block.confidence ?: 0.5f).coerceAtLeast(MIN_SCORE)
        // A doubtful reading earns nothing from its script: noise often comes out as Hangul.
        if ((reading.block.confidence ?: 0.5f) < RELIABLE) return score
        // Hangul and kana only come out when that script is really there; stray Latin or Han often does not.
        if (script == reading.recogniser && (script == Script.KOREAN || script == Script.JAPANESE)) score += 0.35f
        if (script == reading.recogniser && script == Script.CHINESE) score += 0.15f
        if (wanted != null && script == wanted && reading.recogniser == wanted) score += 1f
        return score
    }

    private fun covers(first: TextBlock, second: TextBlock): Boolean {
        val a = first.box
        val b = second.box
        val width = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
        val height = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
        val smaller = minOf(
            (a.right - a.left).coerceAtLeast(1).toLong() * (a.bottom - a.top).coerceAtLeast(1),
            (b.right - b.left).coerceAtLeast(1).toLong() * (b.bottom - b.top).coerceAtLeast(1),
        )
        return width.toLong() * height >= smaller * SAME_PLACE
    }
}
// KMK <--
