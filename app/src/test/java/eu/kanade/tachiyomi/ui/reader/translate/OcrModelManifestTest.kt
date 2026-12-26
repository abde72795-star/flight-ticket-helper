package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.File

class OcrModelManifestTest {

    private val manifest = OcrModelManifest.parse(File("src/main/assets/${OcrModelManifest.ASSET}").readText())

    @Test
    fun everyRecogniserALanguageCanRouteToIsListed() {
        val languages = listOf("auto", "en", "es", "ar", "ru", "uk", "sr-Cyrl", "ko", "hi", "th", "el", "ta", "te", "ja", "zh")
        val listed = manifest.all.map { it.repository to it.file }.toSet()
        val missing = languages
            .flatMap { listOf(PaddleOcrMath.recognitionRepo(it, false), PaddleOcrMath.recognitionRepo(it, true)) }
            .flatMap { listOf(it to "inference.onnx", it to "inference.yml") }
            .filterNot { it in listed }
        missing.shouldBeEmpty()
    }

    @Test
    fun noEntryDownloadsFromAMovingBranch() {
        manifest.all.filter { it.revision == "main" || it.revision == "master" }.shouldBeEmpty()
    }

    @Test
    fun anUnpinnedOrUnknownModelIsNeverDownloaded() {
        val unpinned = OcrModelManifest.parse("""{"models":[{"repository":"a/b","revision":"","file":"x","sha256":""}]}""")
        shouldThrow<IllegalStateException> { unpinned.require("a/b", "x") }
        shouldThrow<IllegalStateException> { unpinned.require("a/b", "y") }
    }

    @Test
    fun theUrlCarriesThePinnedRevision() {
        OcrModelManifest.Model("a/b", "abc", "x.onnx", "s").url shouldBe "https://huggingface.co/a/b/resolve/abc/x.onnx"
    }
}
// KMK <--
