package eu.kanade.tachiyomi.ui.reader.translate

import android.graphics.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OcrTextSanitizerTest {
    @Test
    fun knownReadFirstWatermarkIsRemoved() {
        OcrTextSanitizer.clean("READ FIRST AT MANHUAPLUS.COM") shouldBe ""
    }

    @Test
    fun urlIsRemovedWithoutLosingDialogue() {
        OcrTextSanitizer.clean("WELCOME TO THE CITY https://example.com/chapter") shouldBe
            "WELCOME TO THE CITY"
    }

    @Test
    fun symbolNoiseIsRemovedButShortDialogueIsPreserved() {
        OcrTextSanitizer.clean("!!!") shouldBe ""
        OcrTextSanitizer.clean("NO!") shouldBe "NO!"
    }

    @Test
    fun sanitisedTextIsTheTextKeptForTranslation() {
        val block = TextBlock(Rect(10, 10, 100, 40), "READ FIRST AT example.com")
        OcrTextSanitizer.filter(listOf(block)) shouldBe emptyList()
    }

    // KMK -->
    @Test
    fun theWordComDropsTheSiteNameBeforeItOnThatLine() {
        OcrTextSanitizer.clean("QIMANGA COM") shouldBe ""
        OcrTextSanitizer.clean("VISIT QIMANGA COM") shouldBe ""
        OcrTextSanitizer.clean("QIMANGA.COM") shouldBe ""
        OcrTextSanitizer.clean("HELLO\nQIMANGA COM") shouldBe "HELLO"
        OcrTextSanitizer.clean("QIMANGA COM\nHELLO") shouldBe "HELLO"
    }

    @Test
    fun misreadDoubleMComWatermarkIsRemovedWithoutChangingDialogue() {
        OcrTextSanitizer.clean("WA.COMM") shouldBe ""
        OcrTextSanitizer.clean("HELLO WA.COMM") shouldBe "HELLO"
        OcrTextSanitizer.clean("THE COMMISSION IS HERE") shouldBe "THE COMMISSION IS HERE"
    }

    @Test
    fun wordsThatOnlyContainComAreKept() {
        OcrTextSanitizer.clean("COME HERE") shouldBe "COME HERE"
        OcrTextSanitizer.clean("COMING SOON") shouldBe "COMING SOON"
        OcrTextSanitizer.clean("WELCOME COMRADE") shouldBe "WELCOME COMRADE"
        OcrTextSanitizer.clean("A COMIC") shouldBe "A COMIC"
    }

    @Test
    fun scanSiteAndRecruitmentWatermarksAreRemovedWithoutDroppingDialogue() {
        OcrTextSanitizer.clean("Discover more chaptersS on QUMANHWACOM") shouldBe ""
        OcrTextSanitizer.clean("qIMANHWAGOM") shouldBe ""
        OcrTextSanitizer.clean("ODSCORD.68/shayRtvEy") shouldBe ""
        OcrTextSanitizer.clean("READ AT ONCE!") shouldBe "READ AT ONCE!"
        OcrTextSanitizer.clean("READ AT") shouldBe "READ AT"
        OcrTextSanitizer.clean("WE ARE\nRECRUITING\nJAPANESE TRANSLATORS") shouldBe ""
        OcrTextSanitizer.clean("FATHER, PLEASE DON'T PANIC.\nTHE SHEN FAMILY IS STRONG.") shouldBe
            "FATHER, PLEASE DON'T PANIC. THE SHEN FAMILY IS STRONG."
        OcrTextSanitizer.clean("WE ARE GOING TO THE FAMILY HEAD.") shouldBe
            "WE ARE GOING TO THE FAMILY HEAD."
        OcrTextSanitizer.filter(
            listOf(
                TextBlock(Rect(270, 8999, 559, 9069), "READ AT"),
                TextBlock(Rect(154, 9072, 698, 9154), "MANGAMOB.COM"),
            ),
        ).map { it.text } shouldBe emptyList()
        OcrTextSanitizer.filter(
            listOf(
                TextBlock(Rect(520, 8505, 605, 8536), "WE ARE"),
                TextBlock(Rect(417, 8532, 673, 8577), "RECRUITING"),
            ),
        ).map { it.text } shouldBe emptyList()
    }

    @Test
    fun advertisingFooterTyposAreRemovedButCommonDialogueSurvives() {
        OcrTextSanitizer.clean("-WEARE WATING YO0") shouldBe ""
        OcrTextSanitizer.clean("RTL 18-28 KOREAN TRANSLATORS") shouldBe ""
        OcrTextSanitizer.clean("WE ARE WAITING FOR YOU") shouldBe "WE ARE WAITING FOR YOU"
    }

    @Test
    fun misreadSiteSuffixesAreDropped() {
        OcrTextSanitizer.clean("IMANGA.CON") shouldBe ""
        OcrTextSanitizer.clean("QIMANGA.GOM") shouldBe ""
        OcrTextSanitizer.clean("QIMANGA.CORN") shouldBe ""
        OcrTextSanitizer.clean("HELLO\nIMANGA.CON") shouldBe "HELLO"
        OcrTextSanitizer.clean("I CON") shouldBe "I CON"
        OcrTextSanitizer.clean("ICON. GOMEZ") shouldBe "ICON. GOMEZ"
    }
    // KMK <--

    @org.junit.jupiter.api.Test
    fun `line art read as one repeated letter is dropped, screams are kept`() {
        org.junit.jupiter.api.Assertions.assertEquals("", OcrTextSanitizer.clean("CCCCCCCC"))
        org.junit.jupiter.api.Assertions.assertEquals("AAAAAAA!", OcrTextSanitizer.clean("AAAAAAA!"))
    }

    @org.junit.jupiter.api.Test
    fun `specks are dropped, real small or unscored text is kept`() {
        org.junit.jupiter.api.Assertions.assertTrue(OcrTextSanitizer.isSpeck("1", 2, 6, 0.24f))
        org.junit.jupiter.api.Assertions.assertTrue(OcrTextSanitizer.isSpeck("品", 20, 20, 0.07f))
        org.junit.jupiter.api.Assertions.assertFalse(OcrTextSanitizer.isSpeck("一", 40, 8, 0.9f))
        org.junit.jupiter.api.Assertions.assertFalse(OcrTextSanitizer.isSpeck("HELLO", 60, 20, 0.12f))
        org.junit.jupiter.api.Assertions.assertFalse(OcrTextSanitizer.isSpeck("a", 6, 6, null))
    }
}
