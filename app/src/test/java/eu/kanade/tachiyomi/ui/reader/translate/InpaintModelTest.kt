package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `only Hayai Nano and OpenCV are available in the restoration cycle`() {
        InpaintModel.entries.size shouldBe 2
        InpaintModel.HAYAI_NANO.next(1) shouldBe InpaintModel.OPENCV
        InpaintModel.OPENCV.next(1) shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.OPENCV.next(-1) shouldBe InpaintModel.HAYAI_NANO
    }

    @Test
    fun `old LaMa and experimental selections move to Hayai Nano`() {
        InpaintModel.fromId("lama") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("manga_lama") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("hayai") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("mat") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("hayai_nano") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("opencv") shouldBe InpaintModel.OPENCV
        InpaintModel.fromId("unknown") shouldBe InpaintModel.OPENCV
    }
}
