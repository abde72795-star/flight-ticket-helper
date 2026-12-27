package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AscentModelRegistryTest {

    @Test
    fun `every file of a9i is pinned once`() {
        val entries = AscentModelRegistry.entries
        assertEquals(23, entries.size)
        assertEquals(23, entries.map { it.repo to it.file }.toSet().size)
        assertTrue(entries.all { it.sha256.length == 64 && it.revision.length == 40 && it.size > 0 })
        assertTrue(entries.none { it.url.contains("/resolve/main/") })
    }

    @Test
    fun `the detector and quick recogniser of the app are covered`() {
        assertNotNull(AscentModelRegistry.find(PaddleOcrMath.DET_REPO, "inference.onnx"))
        assertNotNull(AscentModelRegistry.find(PaddleOcrMath.DEFAULT_REC_REPO, "inference.onnx"))
        assertNotNull(AscentModelRegistry.find(PaddleOcrMath.DEFAULT_REC_REPO, "inference.yml"))
    }

    @Test
    fun `a file is accepted only with the right size and hash`() {
        val file = File.createTempFile("model", ".bin").apply {
            deleteOnExit()
            writeText("abc")
        }
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val pinned = AscentModelRegistry.Pinned("r", "f", "v", 3L, hash)
        assertTrue(pinned.matches(file))
        assertFalse(pinned.copy(size = 4L).matches(file))
        assertFalse(pinned.copy(sha256 = "0".repeat(64)).matches(file))
    }
}
