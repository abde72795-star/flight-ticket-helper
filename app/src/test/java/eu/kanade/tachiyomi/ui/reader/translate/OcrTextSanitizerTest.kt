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
    fun misreadSiteSuffixesAreDropped() {
        OcrTextSanitizer.clean("IMANGA.CON") shouldBe ""
        OcrTextSanitizer.clean("QIMANGA.GOM") shouldBe ""
        OcrTextSanitizer.clean("QIMANGA.CORN") shouldBe ""
        OcrTextSanitizer.clean("HELLO\nIMANGA.CON") shouldBe "HELLO"
        OcrTextSanitizer.clean("I CON") shouldBe "I CON"
        OcrTextSanitizer.clean("ICON. GOMEZ") shouldBe "ICON. GOMEZ"
    }
    // KMK <--
}
