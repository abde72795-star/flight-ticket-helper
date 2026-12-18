package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InpaintModelTest {

    @Test
    fun `Shinpo UV is the only background restoration engine`() {
        InpaintModel.entries.size shouldBe 1
        InpaintModel.entries.single() shouldBe InpaintModel.ASCENT_UV
    }

    @Test
    fun `saved choices of removed engines resolve to Shinpo UV`() {
        listOf("lama", "manga_lama", "hayai", "mat", "hayai_nano", "opencv", "ascent", "ascent_uv", "shinpo_uv", "unknown")
            .forEach { InpaintModel.fromId(it) shouldBe InpaintModel.ASCENT_UV }
    }
}
