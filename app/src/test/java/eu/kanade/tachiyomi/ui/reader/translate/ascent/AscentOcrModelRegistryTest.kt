package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOcrModelRegistryTest {

    @Test
    fun testModelRegistryContainsDetectorQuickAndEachSourceRecognizerArtifact() {
        AscentOcrModelRegistry.allFiles.size shouldBe 23
        AscentOcrModelRegistry.detector.fileName shouldBe "det.onnx"
        AscentOcrModelRegistry.quick.model.fileName shouldBe "quick.onnx"
        AscentOcrModelRegistry.quick.dictionary.fileName shouldBe "quick.yml"
    }

    @Test
    fun testChineseAndJapaneseUseTheSameHanDescriptorFromSourceMap() {
        AscentOcrModelRegistry.recognizer(AscentOcrModelRegistry.Language.CHINESE) shouldBe
            AscentOcrModelRegistry.han
        AscentOcrModelRegistry.recognizer(AscentOcrModelRegistry.Language.JAPANESE) shouldBe
            AscentOcrModelRegistry.han
        AscentOcrModelRegistry.recognizer(AscentOcrModelRegistry.Language.AUTO) shouldBe null
    }

    @Test
    fun testArabicSourceDescriptorPreservesReverseOutputFlag() {
        AscentOcrModelRegistry.arabic.reverseOutput shouldBe true
        AscentOcrModelRegistry.latin.reverseOutput shouldBe false
    }

    @Test
    fun testAllModelFilesHaveExactLengthHashesAndImmutableRevisionUrls() {
        AscentOcrModelRegistry.allFiles.forEach { file ->
            file.expectedBytes > 0L shouldBe true
            file.sha256.length shouldBe 64
            file.sha256.matches(Regex("^[a-f0-9]{64}$")) shouldBe true
            val revision = file.downloadUrl.substringAfter("/resolve/").substringBefore('/')
            revision.length shouldBe 40
        }

        AscentOcrModelRegistry.allFiles.map { it.fileName }.distinct().size shouldBe 23
    }

    @Test
    fun testSourcePinnedDetectorAndLanguageModelIdentitiesRemainFixed() {
        AscentOcrModelRegistry.detector.expectedBytes shouldBe 0x1B2B6EL
        AscentOcrModelRegistry.detector.sha256 shouldBe
            "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8"
        AscentOcrModelRegistry.latin.model.expectedBytes shouldBe 0x7AB627L
        AscentOcrModelRegistry.han.model.fileName shouldBe "han.onnx"
        AscentOcrModelRegistry.quick.model.expectedBytes shouldBe 0x44182FL
    }
}
