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
}
