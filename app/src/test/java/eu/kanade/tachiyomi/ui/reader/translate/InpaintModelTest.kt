package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `Hayai, Shinpo UV and OpenCV cycle in the background restoration chooser`() {
        InpaintModel.entries.size shouldBe 3
        InpaintModel.HAYAI_NANO.next(1) shouldBe InpaintModel.ASCENT_UV
        InpaintModel.ASCENT_UV.next(1) shouldBe InpaintModel.OPENCV
        InpaintModel.OPENCV.next(1) shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.HAYAI_NANO.next(-1) shouldBe InpaintModel.OPENCV
        InpaintModel.ASCENT_UV.next(-1) shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.OPENCV.next(-1) shouldBe InpaintModel.ASCENT_UV
    }

    @Test
    fun `legacy inpaint selections resolve to a supported backend`() {
        InpaintModel.fromId("lama") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("manga_lama") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("hayai") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("mat") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("hayai_nano") shouldBe InpaintModel.HAYAI_NANO
        InpaintModel.fromId("ascent") shouldBe InpaintModel.ASCENT_UV
        InpaintModel.fromId("ascent_uv") shouldBe InpaintModel.ASCENT_UV
        InpaintModel.fromId("shinpo_uv") shouldBe InpaintModel.ASCENT_UV
        InpaintModel.fromId("opencv") shouldBe InpaintModel.OPENCV
        InpaintModel.fromId("unknown") shouldBe InpaintModel.OPENCV
    }
}
