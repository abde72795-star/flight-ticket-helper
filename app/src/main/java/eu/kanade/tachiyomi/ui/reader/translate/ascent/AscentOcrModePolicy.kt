package eu.kanade.tachiyomi.ui.reader.translate.ascent

/** Original Ascent z3l mode choices. */
internal enum class AscentOcrMode {
    ML_KIT,
    PP_TINY,
    ML_PLUS_PP,
    PP_FAST,
    PP_FULL,
}

/**
 * Source-backed predicates used by woh.m38414h1(), m38417i1(), m38384T0(), and m38436q().
 *
 * The two independent reader gates are explicit:
 * - m38369M(): low-tier device predicate (not 64-bit, low-RAM, or total RAM below 3 GiB).
 * - f95003K0: true while the current reader batch is being processed.
 */
internal object AscentOcrModePolicy {

    /**
     * woh.m38369M(): the reader's special-read low-tier gate.
     *
     * Preserve all three source conditions independently: non-64-bit process, Android low-RAM
     * classification, or total physical memory strictly below 3 GiB.
     */
    fun isLowTierForSpecialRead(
        is64Bit: Boolean,
        isLowRamDevice: Boolean,
        totalMemoryBytes: Long,
    ): Boolean =
        !is64Bit ||
            isLowRamDevice ||
            totalMemoryBytes < 3L * 1024L * 1024L * 1024L

    /** woh.m38414h1(): ML_KIT, or ML_PLUS_PP for Japanese when ppmerge is absent. */
    fun prefersMlKitForMode(
        mode: AscentOcrMode,
        language: AscentOcrModelRegistry.Language,
    ): Boolean = when (mode) {
        AscentOcrMode.ML_KIT -> true
        AscentOcrMode.ML_PLUS_PP -> language == AscentOcrModelRegistry.Language.JAPANESE
        AscentOcrMode.PP_TINY,
        AscentOcrMode.PP_FAST,
        AscentOcrMode.PP_FULL,
        -> false
    }

    /** znh also starts with ML Kit for ML_KIT and ML_PLUS_PP when the read is not special. */
    fun modeMayStartWithMlKit(mode: AscentOcrMode): Boolean =
        mode == AscentOcrMode.ML_KIT || mode == AscentOcrMode.ML_PLUS_PP

    /** h1t.a(language.name()) > 0: only Chinese, Japanese, and Korean get a positive weight. */
    fun hasDedicatedCjkWeight(language: AscentOcrModelRegistry.Language): Boolean =
        when (language) {
            AscentOcrModelRegistry.Language.CHINESE,
            AscentOcrModelRegistry.Language.JAPANESE,
            AscentOcrModelRegistry.Language.KOREAN,
            -> true
            else -> false
        }


    /** rkh.a(): the original enum marks ordinal >= 5 as a dedicated Paddle script. */
    fun hasDedicatedPaddleLanguage(language: AscentOcrModelRegistry.Language): Boolean =
        when (language) {
            AscentOcrModelRegistry.Language.CYRILLIC,
            AscentOcrModelRegistry.Language.GREEK,
            AscentOcrModelRegistry.Language.ARABIC,
            AscentOcrModelRegistry.Language.DEVANAGARI,
            AscentOcrModelRegistry.Language.THAI,
            AscentOcrModelRegistry.Language.TAMIL,
            AscentOcrModelRegistry.Language.TELUGU,
            -> true
            else -> false
        }

    /**
     * woh.m38384T0(): the a9i registry must contain the script. Latin is excluded for
     * Vietnamese pages (source string starts with "vi").
     */
    fun hasPaddleRecognizer(
        language: AscentOcrModelRegistry.Language,
        sourceLanguageTag: String,
    ): Boolean {
        if (AscentOcrModelRegistry.recognizer(language) == null) return false
        return language != AscentOcrModelRegistry.Language.LATIN ||
            !sourceLanguageTag.startsWith("vi", ignoreCase = true)
    }

    /**
     * woh.m38436q(): mode predicate, CJK weighting, both independent page gates, registry
     * support, and READY model status must all hold.
     */
    fun specialReadPrefersPaddle(
        mode: AscentOcrMode,
        language: AscentOcrModelRegistry.Language,
        sourceLanguageTag: String,
        sourceIsLowTier: Boolean,
        translationBatchInProgress: Boolean,
        paddleAvailability: AscentPaddleAvailability,
    ): Boolean =
        prefersMlKitForMode(mode, language) &&
            hasDedicatedCjkWeight(language) &&
            !sourceIsLowTier &&
            !translationBatchInProgress &&
            hasPaddleRecognizer(language, sourceLanguageTag) &&
            paddleAvailability == AscentPaddleAvailability.READY
}
