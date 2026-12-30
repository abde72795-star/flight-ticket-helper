package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOcrCacheKeyTest {

    @Test
    fun testUsesTheExactThreePartSourceConcatenationWithoutSeparators() {
        AscentOcrCacheKey.build(
            modelName = "latin.onnx",
            quickSuffix = "+quick",
            options = "threads=4,quick=1",
        ) shouldBe "latin.onnx+quickthreads=4,quick=1"
    }

    @Test
    fun testQuickSuffixIsEmptyOnlyWhenItsSourceConditionIsMetByTheCaller() {
        AscentOcrCacheKey.build("latin.onnx", "", "raw-options") shouldBe
            "latin.onnxraw-options"
    }
}
