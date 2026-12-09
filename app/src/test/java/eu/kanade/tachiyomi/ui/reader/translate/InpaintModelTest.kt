package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `only LaMa and OpenCV are available in the chooser cycle`() {
        InpaintModel.entries shouldBe listOf(InpaintModel.LAMA, InpaintModel.OPENCV)
        InpaintModel.LAMA.next(1) shouldBe InpaintModel.OPENCV
        InpaintModel.OPENCV.next(1) shouldBe InpaintModel.LAMA
        InpaintModel.OPENCV.next(-1) shouldBe InpaintModel.LAMA
    }

    @Test
    fun `legacy inpainting selections migrate to LaMa`() {
        InpaintModel.fromId("hayai") shouldBe InpaintModel.LAMA
        InpaintModel.fromId("mat") shouldBe InpaintModel.LAMA
        InpaintModel.fromId("aot_gan") shouldBe InpaintModel.LAMA
        InpaintModel.fromId("manga_lama") shouldBe InpaintModel.LAMA
    }

    @Test
    fun `LaMa download uses a pinned SHA256`() {
        InpaintModel.LAMA.sha256.length shouldBe 64
        InpaintModel.LAMA.url.endsWith(".onnx") shouldBe true
        InpaintModel.OPENCV.sha256 shouldBe ""
    }
}
