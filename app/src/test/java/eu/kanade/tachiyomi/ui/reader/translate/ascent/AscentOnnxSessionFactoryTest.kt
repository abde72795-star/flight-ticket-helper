package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOnnxSessionFactoryTest {

    private fun profile(
        threads: Int = 4,
        lines: Int = 2,
        block: Boolean = true,
        spin: Boolean = true,
    ) = AscentPaddleEngineManager.DeviceProfile(
        lowTier = false,
        maxPixels = 2_000_000,
        block = block,
        spin = spin,
        lines = lines,
        threads = threads,
    )

    @Test
    fun testDetectorUsesSourceCpuArenaAndMemoryPatternFlags() {
        val settings = AscentOnnxSessionFactory.settings(
            AscentOnnxSessionFactory.Role.DETECTOR,
            profile(block = true),
        )

        settings.intraOpThreads shouldBe 4
        settings.interOpThreads shouldBe 1
        settings.cpuArena shouldBe false
        settings.memoryPatternOptimization shouldBe true
        settings.allowSpinning shouldBe true
    }

    @Test
    fun testRecognizerUsesSingleIntraOpThreadWhenLineWorkersAreEnabled() {
        val settings = AscentOnnxSessionFactory.settings(
            AscentOnnxSessionFactory.Role.RECOGNIZER,
            profile(threads = 6, lines = 3),
        )

        settings.intraOpThreads shouldBe 1
        settings.cpuArena shouldBe true
        settings.memoryPatternOptimization shouldBe false
        settings.allowSpinning shouldBe true
    }

    @Test
    fun testRecognizerUsesConfiguredThreadsWhenLineWorkerPoolIsDisabled() {
        val settings = AscentOnnxSessionFactory.settings(
            AscentOnnxSessionFactory.Role.QUICK_RECOGNIZER,
            profile(threads = 5, lines = 0),
        )

        settings.intraOpThreads shouldBe 5
        settings.cpuArena shouldBe true
        settings.memoryPatternOptimization shouldBe false
    }

    @Test
    fun testSpinFalseDisablesOnnxIntraOpSpinning() {
        val detector = AscentOnnxSessionFactory.settings(
            AscentOnnxSessionFactory.Role.DETECTOR,
            profile(spin = false),
        )
        val recognizer = AscentOnnxSessionFactory.settings(
            AscentOnnxSessionFactory.Role.RECOGNIZER,
            profile(spin = false),
        )

        detector.allowSpinning shouldBe false
        recognizer.allowSpinning shouldBe false
    }

    @Test
    fun testDictionarySpecialTokensMatchB2k() {
        AscentOcrDictionary.withSpecialTokens(listOf("a", "b", "c")) shouldBe
            listOf("blank", "a", "b", "c", " ")
        AscentOcrDictionary.withSpecialTokens(emptyList()) shouldBe
            listOf("blank", " ")
    }
}
