package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry.Language

/**
 * Source-derived route decisions extracted from znh.invokeSuspend().
 *
 * Mode predicates remain separate inputs until the matching woh methods are ported; the
 * recognizer availability itself is now the exact n9i/m9i enum rather than an integer ordinal.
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
        if (modeAllowsMlKit) return Engine.ML_KIT
        if (!specialRead && (modeForcesMlKit || preferMlKitFirst)) return Engine.ML_KIT
        return Engine.PADDLE
    }

    fun initialFailureAction(
        recogniserClosed: Boolean,
    ): InitialFailureAction =
        if (recogniserClosed) InitialFailureAction.PROPAGATE_CLOSED
        else InitialFailureAction.CONTINUE_TO_PADDLE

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
        val lastFailure = lastOptionalModuleFailureAt ?: return FallbackFailureAction.PROPAGATE
        return if (nowElapsedRealtime - lastFailure > OPTIONAL_MODULE_TIMEOUT_MS) {
            FallbackFailureAction.CONTINUE_TO_PADDLE_STATUS
        } else {
            FallbackFailureAction.PROPAGATE
        }
    }

    /**
     * The source uses a special branch for AUTO: its pending/fetching state reaches Paddle and
     * a no-result outcome becomes an empty list; failed/none states return an empty list without
     * attempting Paddle. Script-specific languages enter Paddle only when n9i reports READY.
     */
    fun requiresPaddleAttempt(
        language: Language,
        availability: AscentPaddleAvailability,
    ): Boolean = when (language) {
        Language.AUTO -> availability == AscentPaddleAvailability.FETCHING
        else -> availability == AscentPaddleAvailability.READY
    }

    fun returnsEmptyBeforePaddleForAutoLanguage(
        language: Language,
        availability: AscentPaddleAvailability,
    ): Boolean = language == Language.AUTO &&
        availability in setOf(
            AscentPaddleAvailability.FAILED,
            AscentPaddleAvailability.NONE,
            AscentPaddleAvailability.UNKNOWN,
        )

    fun returnsEmptyAfterPaddleMissForAutoLanguage(
        language: Language,
        availability: AscentPaddleAvailability,
    ): Boolean = language == Language.AUTO &&
        availability == AscentPaddleAvailability.FETCHING
}
