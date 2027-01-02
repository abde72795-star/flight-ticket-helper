package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ComicSfxGlossaryTest {

    @Test
    fun `maps exact comic SFX with preserved punctuation`() {
        ComicSfxGlossary.lookup("SQUELCH", "ar") shouldBe "بِشّ"
        ComicSfxGlossary.lookup("HUFF...", "ar") shouldBe "هوف..."
        ComicSfxGlossary.lookup("GAH...", "ar") shouldBe "آه..."
        ComicSfxGlossary.lookup("WHOA!", "ar") shouldBe "واو!"
        ComicSfxGlossary.lookup("PULL", "ar") shouldBe "سَحْب"
        ComicSfxGlossary.lookup("STEP", "ar") shouldBe "خطوة"
        ComicSfxGlossary.lookup("碰一", "ar") shouldBe "طاخ"
        ComicSfxGlossary.lookup("啧……", "ar") shouldBe "تسك..."
        ComicSfxGlossary.lookup("嘿嘿……", "ar") shouldBe "هي هي..."
        ComicSfxGlossary.lookup("嘿嘿嘿", "ar") shouldBe "ههههه"
        ComicSfxGlossary.lookup("冷静冷静……", "ar") shouldBe "اهدأ... اهدأ..."
    }

    @Test
    fun `leaves dialogue sentences and non-Arabic targets untouched`() {
        ComicSfxGlossary.lookup("WHOA, SOMEONE'S GOT A LOT OF ENERGY.", "ar") shouldBe null
        ComicSfxGlossary.lookup("SQUELCH", "en") shouldBe null
        ComicSfxGlossary.normalizeSource("碰一") shouldBe "碰"
        ComicSfxGlossary.normalizeSource("冷静冷静…………") shouldBe "冷静冷静…"
    }
}
