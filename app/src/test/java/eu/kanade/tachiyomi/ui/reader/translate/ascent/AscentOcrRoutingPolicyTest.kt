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
    fun testN9iAvailabilityUsesTheFourOriginalM9iStates() {
        AscentPaddleAvailability.fromSourceOrdinal(0) shouldBe AscentPaddleAvailability.READY
        AscentPaddleAvailability.fromSourceOrdinal(1) shouldBe AscentPaddleAvailability.FETCHING
        AscentPaddleAvailability.fromSourceOrdinal(2) shouldBe AscentPaddleAvailability.FAILED
        AscentPaddleAvailability.fromSourceOrdinal(3) shouldBe AscentPaddleAvailability.NONE
        AscentPaddleAvailability.fromSourceOrdinal(4) shouldBe AscentPaddleAvailability.UNKNOWN

        AscentOcrRoutingPolicy.requiresPaddleAttempt(
            Language.LATIN,
            AscentPaddleAvailability.READY,
        ) shouldBe true
        AscentOcrRoutingPolicy.requiresPaddleAttempt(
            Language.LATIN,
            AscentPaddleAvailability.FETCHING,
        ) shouldBe false
        AscentOcrRoutingPolicy.requiresPaddleAttempt(
            Language.AUTO,
            AscentPaddleAvailability.READY,
        ) shouldBe false
        AscentOcrRoutingPolicy.requiresPaddleAttempt(
            Language.AUTO,
            AscentPaddleAvailability.FETCHING,
        ) shouldBe true

        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(
            Language.AUTO,
            AscentPaddleAvailability.FETCHING,
        ) shouldBe false
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(
            Language.AUTO,
            AscentPaddleAvailability.FAILED,
        ) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(
            Language.AUTO,
            AscentPaddleAvailability.NONE,
        ) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(
            Language.AUTO,
            AscentPaddleAvailability.UNKNOWN,
        ) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyAfterPaddleMissForAutoLanguage(
            Language.AUTO,
            AscentPaddleAvailability.FETCHING,
        ) shouldBe true
        AscentOcrRoutingPolicy.returnsEmptyAfterPaddleMissForAutoLanguage(
            Language.AUTO,
            AscentPaddleAvailability.NONE,
        ) shouldBe false
        AscentOcrRoutingPolicy.returnsEmptyBeforePaddleForAutoLanguage(
            Language.LATIN,
            AscentPaddleAvailability.FAILED,
        ) shouldBe false
    }
}
