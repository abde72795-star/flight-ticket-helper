package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ReadingModeTest {

    @Test
    fun `fastest uses ML Kit only`() {
        ReadingMode.forLevel(0, "ja") shouldBe ReadingMode.ML_KIT
        ReadingMode.ML_KIT.sure shouldBe 0.85f
    }

    @Test
    fun `balanced selects mixed reading for CJK and Tiny Quick for other languages`() {
        ReadingMode.forLevel(1, "ja") shouldBe ReadingMode.ML_PLUS_PP
        ReadingMode.forLevel(1, "ko") shouldBe ReadingMode.ML_PLUS_PP
        ReadingMode.forLevel(1, TranslationLanguages.AUTO) shouldBe ReadingMode.ML_PLUS_PP
        ReadingMode.forLevel(1, "en") shouldBe ReadingMode.PP_TINY
        ReadingMode.PP_TINY.sure shouldBe 0.85f
    }

    @Test
    fun `careful uses strict PP OCR confidence and never trusts the quick result by threshold`() {
        ReadingMode.forLevel(2, "ja") shouldBe ReadingMode.PP_FAST
        ReadingMode.PP_FAST.sure shouldBe 0.97f
        ReadingMode.PP_FULL.sure shouldBe 2.0f
    }

    @Test
    fun `out of range levels are safely clamped`() {
        ReadingMode.forLevel(-10, "en") shouldBe ReadingMode.ML_KIT
        ReadingMode.forLevel(99, "en") shouldBe ReadingMode.PP_FAST
    }
}
