package eu.kanade.tachiyomi.ui.reader.translate.ascent

import eu.kanade.tachiyomi.ui.reader.translate.ascent.AscentOcrModelRegistry.Language
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOcrModePolicyTest {

    @Test
    fun originalModePredicateIsJapaneseSpecificForMixedMode() {
        AscentOcrModePolicy.prefersMlKitForMode(AscentOcrMode.ML_KIT, Language.LATIN) shouldBe true
        AscentOcrModePolicy.prefersMlKitForMode(AscentOcrMode.ML_PLUS_PP, Language.JAPANESE) shouldBe true
        AscentOcrModePolicy.prefersMlKitForMode(AscentOcrMode.ML_PLUS_PP, Language.CHINESE) shouldBe false
        AscentOcrModePolicy.prefersMlKitForMode(AscentOcrMode.PP_TINY, Language.JAPANESE) shouldBe false
        AscentOcrModePolicy.modeMayStartWithMlKit(AscentOcrMode.ML_PLUS_PP) shouldBe true
        AscentOcrModePolicy.modeMayStartWithMlKit(AscentOcrMode.PP_FULL) shouldBe false
    }

    @Test
    fun onlyCjkLanguagesHaveTheOriginalPositiveWeight() {
        AscentOcrModePolicy.hasDedicatedCjkWeight(Language.CHINESE) shouldBe true
        AscentOcrModePolicy.hasDedicatedCjkWeight(Language.JAPANESE) shouldBe true
        AscentOcrModePolicy.hasDedicatedCjkWeight(Language.KOREAN) shouldBe true
        AscentOcrModePolicy.hasDedicatedCjkWeight(Language.LATIN) shouldBe false
        AscentOcrModePolicy.hasDedicatedCjkWeight(Language.ARABIC) shouldBe false
    }

    @Test
    fun registryAndVietnameseLatinExclusionMatchWohPredicate() {
        AscentOcrModePolicy.hasPaddleRecognizer(Language.JAPANESE, "ja") shouldBe true
        AscentOcrModePolicy.hasPaddleRecognizer(Language.LATIN, "en") shouldBe true
        AscentOcrModePolicy.hasPaddleRecognizer(Language.LATIN, "vi-VN") shouldBe false
        AscentOcrModePolicy.hasPaddleRecognizer(Language.AUTO, "auto") shouldBe false
    }


    @Test
    fun sourceLowTierGateMatchesTheOriginalThreeGibAndAndroidProfilePredicate() {
        AscentOcrModePolicy.isLowTierForSpecialRead(
            is64Bit = true,
            isLowRamDevice = false,
            totalMemoryBytes = 3_221_225_472L,
        ) shouldBe false

        AscentOcrModePolicy.isLowTierForSpecialRead(
            is64Bit = true,
            isLowRamDevice = false,
            totalMemoryBytes = 3_221_225_471L,
        ) shouldBe true

        AscentOcrModePolicy.isLowTierForSpecialRead(
            is64Bit = true,
            isLowRamDevice = true,
            totalMemoryBytes = 8_589_934_592L,
        ) shouldBe true

        AscentOcrModePolicy.isLowTierForSpecialRead(
            is64Bit = false,
            isLowRamDevice = false,
            totalMemoryBytes = 8_589_934_592L,
        ) shouldBe true
    }

    @Test
    fun specialReadPaddlePrefetchRequiresEverySourceGate() {
        val mode = AscentOcrMode.ML_PLUS_PP
        val lang = Language.JAPANESE

        AscentOcrModePolicy.specialReadPrefersPaddle(
            mode, lang, "ja", sourceIsLowTier = false, translationBatchInProgress = false,
            paddleAvailability = AscentPaddleAvailability.READY,
        ) shouldBe true

        AscentOcrModePolicy.specialReadPrefersPaddle(
            mode, lang, "ja", sourceIsLowTier = true, translationBatchInProgress = false,
            paddleAvailability = AscentPaddleAvailability.READY,
        ) shouldBe false

        AscentOcrModePolicy.specialReadPrefersPaddle(
            mode, lang, "ja", sourceIsLowTier = false, translationBatchInProgress = true,
            paddleAvailability = AscentPaddleAvailability.READY,
        ) shouldBe false

        AscentOcrModePolicy.specialReadPrefersPaddle(
            mode, lang, "ja", sourceIsLowTier = false, translationBatchInProgress = false,
            paddleAvailability = AscentPaddleAvailability.FETCHING,
        ) shouldBe false

        AscentOcrModePolicy.specialReadPrefersPaddle(
            AscentOcrMode.PP_FULL, lang, "ja", sourceIsLowTier = false, translationBatchInProgress = false,
            paddleAvailability = AscentPaddleAvailability.READY,
        ) shouldBe false
    }
}
