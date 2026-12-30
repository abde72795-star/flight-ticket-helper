package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry.Language
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrRoutingPolicy.Engine
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrRoutingPolicy.FallbackFailureAction
import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrRoutingPolicy.InitialFailureAction
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOcrRoutingPolicyTest {

    @Test
    fun testForcePaddleAutoLanguageAndUnavailableMlkitSelectPaddleFirst() {
        AscentOcrRoutingPolicy.initialEngine(
            language = Language.LATIN,
            forcePaddle = true,
            mlKitUnavailable = false,
            modeAllowsMlKit = true,
            modeForcesMlKit = false,
            specialRead = false,
            specialReadPrefersPaddle = false,
            preferMlKitFirst = true,
        ) shouldBe Engine.PADDLE

        AscentOcrRoutingPolicy.initialEngine(
            language = Language.AUTO,
            forcePaddle = false,
            mlKitUnavailable = false,
            modeAllowsMlKit = true,
            modeForcesMlKit = false,
            specialRead = false,
            specialReadPrefersPaddle = false,
            preferMlKitFirst = true,
        ) shouldBe Engine.PADDLE

        AscentOcrRoutingPolicy.initialEngine(
            language = Language.LATIN,
            forcePaddle = false,
            mlKitUnavailable = true,
            modeAllowsMlKit = true,
            modeForcesMlKit = false,
            specialRead = false,
            specialReadPrefersPaddle = false,
            preferMlKitFirst = true,
        ) shouldBe Engine.PADDLE
    }

    @Test
    fun testModeGatesAndMlkitFirstPreferenceFollowTheSourceBranchOrder() {
        AscentOcrRoutingPolicy.initialEngine(
            language = Language.LATIN,
            forcePaddle = false,
            mlKitUnavailable = false,
            modeAllowsMlKit = true,
            modeForcesMlKit = false,
            specialRead = false,
            specialReadPrefersPaddle = false,
            preferMlKitFirst = false,
        ) shouldBe Engine.ML_KIT

        AscentOcrRoutingPolicy.initialEngine(
            language = Language.LATIN,
            forcePaddle = false,
            mlKitUnavailable = false,
            modeAllowsMlKit = false,
            modeForcesMlKit = false,
            specialRead = false,
            specialReadPrefersPaddle = true,
            preferMlKitFirst = true,
        ) shouldBe Engine.ML_KIT

        AscentOcrRoutingPolicy.initialEngine(
            language = Language.LATIN,
            forcePaddle = false,
            mlKitUnavailable = false,
            modeAllowsMlKit = false,
            modeForcesMlKit = false,
            specialRead = true,
            specialReadPrefersPaddle = false,
            preferMlKitFirst = true,
        ) shouldBe Engine.PADDLE
    }

    @Test
    fun testSpecialReadMaySelectPaddleBeforeAllowedMlkit() {
        AscentOcrRoutingPolicy.initialEngine(
            language = Language.LATIN,
            forcePaddle = false,
            mlKitUnavailable = false,
            modeAllowsMlKit = true,
            modeForcesMlKit = false,
            specialRead = true,
            specialReadPrefersPaddle = true,
            preferMlKitFirst = true,
        ) shouldBe Engine.PADDLE
    }

    @Test
    fun testFirstMlkitAttemptPropagatesOnlyAClosedRecognizer() {
        AscentOcrRoutingPolicy.initialFailureAction(recogniserClosed = true) shouldBe
            InitialFailureAction.PROPAGATE_CLOSED
        AscentOcrRoutingPolicy.initialFailureAction(recogniserClosed = false) shouldBe
            InitialFailureAction.CONTINUE_TO_PADDLE
    }

    @Test
    fun testFallbackMlkitFailurePropagatesOrdinaryAndClosedErrors() {
        AscentOcrRoutingPolicy.fallbackFailureAction(
            recogniserClosed = true,
            mlKitGone = false,
            optionalModuleFailure = false,
            lastOptionalModuleFailureAt = null,
            nowElapsedRealtime = 300_000L,
        ) shouldBe FallbackFailureAction.PROPAGATE

        AscentOcrRoutingPolicy.fallbackFailureAction(
            recogniserClosed = false,
            mlKitGone = false,
            optionalModuleFailure = false,
            lastOptionalModuleFailureAt = null,
            nowElapsedRealtime = 300_000L,
        ) shouldBe FallbackFailureAction.PROPAGATE
    }

    @Test
    fun testMlkitGoneContinuesToPaddleStatusRouting() {
        AscentOcrRoutingPolicy.fallbackFailureAction(
            recogniserClosed = false,
            mlKitGone = true,
            optionalModuleFailure = false,
            lastOptionalModuleFailureAt = null,
            nowElapsedRealtime = 100_000L,
        ) shouldBe FallbackFailureAction.CONTINUE_TO_PADDLE_STATUS
    }

    @Test
    fun testOptionalModuleNeedsATimestampOlderThanStrictlyTwoMinutes() {
        val last = 100_000L
        AscentOcrRoutingPolicy.fallbackFailureAction(
            recogniserClosed = false,
            mlKitGone = false,
            optionalModuleFailure = true,
            lastOptionalModuleFailureAt = null,
            nowElapsedRealtime = last + 200_000L,
        ) shouldBe FallbackFailureAction.PROPAGATE

        AscentOcrRoutingPolicy.fallbackFailureAction(
            recogniserClosed = false,
            mlKitGone = false,
            optionalModuleFailure = true,
            lastOptionalModuleFailureAt = last,
            nowElapsedRealtime = last + 120_000L,
        ) shouldBe FallbackFailureAction.PROPAGATE

        AscentOcrRoutingPolicy.fallbackFailureAction(
            recogniserClosed = false,
            mlKitGone = false,
            optionalModuleFailure = true,
            lastOptionalModuleFailureAt = last,
            nowElapsedRealtime = last + 120_001L,
        ) shouldBe FallbackFailureAction.CONTINUE_TO_PADDLE_STATUS
    }

    @Test
    fun testOpaqueSourceAvailabilityOrdinalIsNotConvertedToAGuessedEnum() {
        AscentOcrRoutingPolicy.requiresPaddleAttempt(Language.LATIN, 0) shouldBe true
        AscentOcrRoutingPolicy.requiresPaddleAttempt(Language.LATIN, 1) shouldBe false
        AscentOcrRoutingPolicy.requiresPaddleAttempt(Language.AUTO, 0) shouldBe false
        AscentOcrRoutingPolicy.requiresPaddleAttempt(Language.AUTO, 1) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(Language.AUTO, 1) shouldBe false
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(Language.AUTO, 2) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(Language.AUTO, 4) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyAfterPaddleMissForAutoLanguage(Language.AUTO, 1) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyAfterPaddleMissForAutoLanguage(Language.AUTO, 4) shouldBe false
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(Language.LATIN, 2) shouldBe false
    }
}
