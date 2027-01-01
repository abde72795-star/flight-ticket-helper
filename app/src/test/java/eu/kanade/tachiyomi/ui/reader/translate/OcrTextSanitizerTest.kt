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
    fun wordsThatOnlyContainComAreKept() {
        OcrTextSanitizer.clean("COME HERE") shouldBe "COME HERE"
        OcrTextSanitizer.clean("COMING SOON") shouldBe "COMING SOON"
        OcrTextSanitizer.clean("WELCOME COMRADE") shouldBe "WELCOME COMRADE"
        OcrTextSanitizer.clean("A COMIC") shouldBe "A COMIC"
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

    @Test
    fun ascentSiteNamesAndAdsAreDropped() {
        OcrTextSanitizer.clean("COLAMANGA") shouldBe ""
        OcrTextSanitizer.clean("BAOZIMH") shouldBe ""
        OcrTextSanitizer.clean("MANGA.TOP") shouldBe ""
        OcrTextSanitizer.clean("热辣漫画 好的") shouldBe "好的"
        OcrTextSanitizer.clean("下载APP") shouldBe ""
    }

    @Test
    fun dialogueThatAscentRulesWouldEatIsKept() {
        OcrTextSanitizer.clean("I WANT A BAOZI") shouldBe "I WANT A BAOZI"
        OcrTextSanitizer.clean("MY ANTIFAN") shouldBe "MY ANTIFAN"
        OcrTextSanitizer.clean("HELP,ME!") shouldBe "HELP,ME!"
        OcrTextSanitizer.clean("NEWTOK, NO") shouldBe ", NO"
    }

    @Test
    fun aDomainInsideARealSentenceIsKept() {
        OcrTextSanitizer.clean("WE FIRST MET ON EXAMPLE.COM LAST YEAR") shouldBe
            "WE FIRST MET ON EXAMPLE.COM LAST YEAR"
        OcrTextSanitizer.clean("READ IT AT EXAMPLE.COM") shouldBe "READ IT AT"
    }
    // KMK <--

    // KMK -->
    @Test
    fun crossStrokesAreNotWords() {
        OcrTextSanitizer.isCrossMarks("井 一") shouldBe true
        OcrTextSanitizer.isCrossMarks("井水") shouldBe false
    }

    @Test
    fun trailingDotsDoNotRejectAShortExclamation() {
        listOf("啧……", "吃………:\n吃糖…").forEach { text ->
            OcrPostProcessor.isValidCandidate(text, 10, 10, 200, 90, 1200, 2109, 0.95f, 0.35f) shouldBe true
        }
    }

    @Test
    fun aDoubtfulStrokeIsArtNoise() {
        OcrPostProcessor.isArtNoise("川", 0.69f) shouldBe true
        OcrPostProcessor.isArtNoise("i", 0.90f) shouldBe true
        OcrPostProcessor.isArtNoise("呀…", 0.90f) shouldBe false
        OcrPostProcessor.isArtNoise("啧……", 0.95f) shouldBe false
    }
    // KMK <--
}
