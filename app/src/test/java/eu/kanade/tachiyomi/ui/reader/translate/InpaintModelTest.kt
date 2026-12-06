package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `arrows cycle endlessly between LaMa and OpenCV`() {
        InpaintModel.OPENCV.next(1) shouldBe InpaintModel.LAMA
        InpaintModel.LAMA.next(1) shouldBe InpaintModel.OPENCV
        InpaintModel.OPENCV.next(-1) shouldBe InpaintModel.LAMA
    }

    @Test
    fun `old Hayai preference migrates to LaMa`() {
        InpaintModel.fromId("hayai") shouldBe InpaintModel.LAMA
    }

    @Test
    fun `every downloadable model is pinned to a full hash`() {
        InpaintModel.entries.drop(1).forEach { it.sha256.length shouldBe 64 }
    }
}
