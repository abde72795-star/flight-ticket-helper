package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `all restoration engines are available in the chooser cycle`() {
        InpaintModel.LAMA.next(1) shouldBe InpaintModel.OPENCV
        InpaintModel.OPENCV.next(1) shouldBe InpaintModel.MAT
        InpaintModel.MAT.next(1) shouldBe InpaintModel.AOT_GAN
        InpaintModel.AOT_GAN.next(1) shouldBe InpaintModel.MANGA_LAMA
        InpaintModel.MANGA_LAMA.next(1) shouldBe InpaintModel.LAMA
        InpaintModel.OPENCV.next(-1) shouldBe InpaintModel.LAMA
    }

    @Test
    fun `old Hayai preference migrates to LaMa`() {
        InpaintModel.fromId("hayai") shouldBe InpaintModel.LAMA
    }

    @Test
    fun `downloadable models use pinned hashes or a verified sidecar`() {
        InpaintModel.entries.filter { it != InpaintModel.OPENCV && it != InpaintModel.MAT }
            .forEach { it.sha256.length shouldBe 64 }
        InpaintModel.MAT.sha256 shouldBe "a12b068e31214459b61a0916592ac5a478742ae0154975811cdf7c4ec5104642"
        InpaintModel.MAT.url.endsWith(".onnx") shouldBe true
    }

    @Test
    fun `MAT remains a separate personal testing engine`() {
        InpaintModel.fromId("mat") shouldBe InpaintModel.MAT
        InpaintModel.MAT.megabytes shouldBe 250
    }
}
