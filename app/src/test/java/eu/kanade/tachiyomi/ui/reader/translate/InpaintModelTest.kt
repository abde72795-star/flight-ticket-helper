package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `arrows cycle endlessly both ways`() {
        InpaintModel.OPENCV.next(1) shouldBe InpaintModel.HAYAI
        InpaintModel.HAYAI.next(1) shouldBe InpaintModel.OPENCV
        InpaintModel.OPENCV.next(-1) shouldBe InpaintModel.HAYAI
    }

    @Test
    fun `every download is pinned to a full hash`() {
        InpaintModel.entries.drop(1).forEach { it.sha256.length shouldBe 64 }
    }
}
