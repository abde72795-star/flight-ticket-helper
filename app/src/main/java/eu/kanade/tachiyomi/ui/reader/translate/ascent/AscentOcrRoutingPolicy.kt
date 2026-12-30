package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry.Language

/**
 * Source-derived route decisions extracted from znh.invokeSuspend().
 *
 * This policy keeps the two separate ML Kit failure stages explicit. The original route
 * coroutine and its status-exception mapping are integrated by OcrTranslateController.
 */
internal object AscentOcrRoutingPolicy {

    enum class Engine {
        ML_KIT,
        PADDLE,
    }

    enum class InitialFailureAction {
        PROPAGATE_CLOSED,
        CONTINUE_TO_PADDLE,
    }

    enum class FallbackFailureAction {
        PROPAGATE,
        CONTINUE_TO_PADDLE_STATUS,
    }

    const val OPTIONAL_MODULE_TIMEOUT_MS = 120_000L

    /**
     * Mirrors the first znh route selection before it invokes woh's ML Kit route.
     *
     * [modeAllowsMlKit], [modeForcesMlKit], and [specialReadPrefersPaddle] are calculated
     * from the exact source z3l/woh predicates by the caller; the obfuscated enum names are
     * deliberately not recreated without their enum descriptor source.
     */
    fun initialEngine(
        language: Language,
        forcePaddle: Boolean,
        mlKitUnavailable: Boolean,
        modeAllowsMlKit: Boolean,
        modeForcesMlKit: Boolean,
        specialRead: Boolean,
        specialReadPrefersPaddle: Boolean,
        preferMlKitFirst: Boolean,
    ): Engine {
        if (forcePaddle || language == Language.AUTO || mlKitUnavailable) {
            return Engine.PADDLE
        }

        if (specialRead && modeAllowsMlKit && specialReadPrefersPaddle) {
            return Engine.PADDLE
        }

        if (modeAllowsMlKit) {
            return Engine.ML_KIT
        }

        if (!specialRead && (modeForcesMlKit || preferMlKitFirst)) {
            return Engine.ML_KIT
        }

        return Engine.PADDLE
    }

    /**
     * First ML Kit attempt in znh: RecogniserClosed is always propagated.
     * Other ordinary ML Kit failures mark the ML Kit route unavailable, but an optional
     * module failure is treated as potentially recoverable and is not made global.
     */
    fun initialFailureAction(
        recogniserClosed: Boolean,
    ): InitialFailureAction =
        if (recogniserClosed) {
            InitialFailureAction.PROPAGATE_CLOSED
        } else {
            InitialFailureAction.CONTINUE_TO_PADDLE
        }

    /**
     * The second/fallback ML Kit attempt has stricter error handling:
     * - closed sessions and ordinary errors propagate;
     * - MlKitGone falls through to Paddle;
     * - an optional-module error falls through only when its per-language failure timestamp
     *   is older than 120 seconds (strictly greater, not greater-or-equal).
     */
    fun fallbackFailureAction(
        recogniserClosed: Boolean,
        mlKitGone: Boolean,
        optionalModuleFailure: Boolean,
        lastOptionalModuleFailureAt: Long?,
        nowElapsedRealtime: Long,
    ): FallbackFailureAction {
        if (recogniserClosed) return FallbackFailureAction.PROPAGATE
        if (mlKitGone) return FallbackFailureAction.CONTINUE_TO_PADDLE_STATUS
        if (!optionalModuleFailure) return FallbackFailureAction.PROPAGATE

        val lastFailure = lastOptionalModuleFailureAt
            ?: return FallbackFailureAction.PROPAGATE

        return if (nowElapsedRealtime - lastFailure > OPTIONAL_MODULE_TIMEOUT_MS) {
            FallbackFailureAction.CONTINUE_TO_PADDLE_STATUS
        } else {
            FallbackFailureAction.PROPAGATE
        }
    }

    /**
     * A model status is resolved by n9i and its original enum. Until the enum's class data
     * is available in the diagnostic branch, preserve its source switch ordinal as an
     * opaque integer rather than assigning guessed language/status names.
     */
    fun requiresPaddleAttempt(
        language: Language,
        sourceSwitchOrdinal: Int,
    ): Boolean = when (language) {
        // znh's AUTO branch has a distinct readiness switch: the ready case invokes Paddle
        // and only then converts a no-text result into an empty list.
        Language.AUTO -> sourceSwitchOrdinal == 1
        else -> sourceSwitchOrdinal == 0
    }

    fun returnsEmptyBeforePaddleForAutoLanguage(
        language: Language,
        sourceSwitchOrdinal: Int,
    ): Boolean = language == Language.AUTO && sourceSwitchOrdinal in 2..4

    fun returnsEmptyAfterPaddleMissForAutoLanguage(
        language: Language,
        sourceSwitchOrdinal: Int,
    ): Boolean = language == Language.AUTO && sourceSwitchOrdinal == 1
}
