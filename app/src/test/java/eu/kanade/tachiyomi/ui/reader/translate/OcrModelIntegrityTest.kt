package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class OcrModelIntegrityTest {

    @TempDir
    lateinit var directory: File

    private fun file(name: String, content: String) = File(directory, name).apply { writeText(content) }

    @Test
    fun aMatchingFileIsVerifiedAndPublished() {
        val part = file("model.part", "known-model-test-data")
        val target = File(directory, "model")
        val digest = OcrModelIntegrity.sha256(part)

        OcrModelIntegrity.publish(part, target, digest)

        target.readText() shouldBe "known-model-test-data"
        part.exists() shouldBe false
        OcrModelIntegrity.isTrusted(target, digest) shouldBe true
    }

    @Test
    fun aWrongDownloadIsRejectedAndRemoved() {
        val digest = OcrModelIntegrity.sha256(file("good", "original-data"))
        val part = file("model.part", "modified-data")
        val target = File(directory, "model")

        shouldThrow<IllegalStateException> { OcrModelIntegrity.publish(part, target, digest) }

        part.exists() shouldBe false
        target.exists() shouldBe false
    }

    @Test
    fun aDamagedInstalledFileIsDeletedBeforeAnySessionOpensIt() {
        val digest = OcrModelIntegrity.sha256(file("good", "original-data"))
        val target = file("model", "partial")

        OcrModelIntegrity.isTrusted(target, digest) shouldBe false
        target.exists() shouldBe false
    }

    @Test
    fun anInvalidDigestIsRejected() {
        shouldThrow<IllegalArgumentException> { OcrModelIntegrity.verify(file("m", "test"), "not-a-sha256") }
    }
}
// KMK <--
