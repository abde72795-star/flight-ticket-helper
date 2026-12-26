package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentOcrModelRegistryTest {

    @Test
    fun `every Ascent model has an immutable revision and exact integrity metadata`() {
        val models = listOf(AscentOcrModelRegistry.detector) +
            AscentOcrModelRegistry.recognisers.values +
            AscentOcrModelRegistry.quickRecognizer.values

        assertEquals(23, models.size)
        models.forEach { model ->
            assertTrue(model.revision.matches(Regex("^[a-f0-9]{40}$")), model.repository)
            assertTrue(model.expectedBytes > 0, model.repository)
            assertTrue(model.sha256.matches(Regex("^[a-f0-9]{64}$")), model.repository)
            assertTrue("/resolve/${model.revision}/" in model.url, model.url)
            assertTrue(!model.url.contains("/resolve/main/"), model.url)
            assertEquals(model.localFileName, model.remoteFileName)
        }
    }

    @Test
    fun `all language recogniser assets have both ONNX and YAML descriptors`() {
        val repositories = AscentOcrModelRegistry.recognisers.values
            .map { it.repository }
            .distinct()

        assertEquals(10, repositories.size)
        repositories.forEach { repository ->
            assertNotNull(AscentOcrModelRegistry.find(repository, "inference.onnx"), repository)
            assertNotNull(AscentOcrModelRegistry.find(repository, "inference.yml"), repository)
        }
    }

    @Test
    fun `shared detector and quick recogniser are pinned`() {
        assertEquals(
            "2ba1506c0380b8f0b03dd142459aac66d4421f6c",
            AscentOcrModelRegistry.detector.revision,
        )
        assertNotNull(
            AscentOcrModelRegistry.find(
                "PaddlePaddle/PP-OCRv6_tiny_rec_onnx",
                "inference.onnx",
            ),
        )
    }

    @Test
    fun `Arabic and Han routes resolve to registered Ascent model assets`() {
        assertNotNull(
            AscentOcrModelRegistry.find(
                OcrLanguageProfiles.recognitionRepository("ar", false),
                "inference.onnx",
            ),
        )
        assertNotNull(
            AscentOcrModelRegistry.find(
                OcrLanguageProfiles.recognitionRepository("ja", false),
                "inference.onnx",
            ),
        )
    }
}
