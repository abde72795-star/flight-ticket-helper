package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OcrLanguageProfilesTest {
    private val prefix = "PaddlePaddle/"

    @Test
    fun `Arabic script languages use the Arabic family recogniser`() {
        val expected = prefix + "arabic_PP-OCRv5_mobile_rec_onnx"
        listOf("ar", "fa", "ug", "ur", "ps", "ku", "sd", "bal", "ar-SA", "ku-Arab").forEach {
            OcrLanguageProfiles.recognitionRepository(it, false) shouldBe expected
        }
    }

    @Test
    fun `explicit script subtag wins for multilingual languages`() {
        OcrLanguageProfiles.recognitionRepository("ku-Latn", false) shouldBe prefix + "latin_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ku-Arab", false) shouldBe prefix + "arabic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("sr-Latn", false) shouldBe prefix + "latin_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("sr-Cyrl", false) shouldBe prefix + "cyrillic_PP-OCRv5_mobile_rec_onnx"
        // Bare Serbian does not specify Latin vs Cyrillic; never guess a writing system.
        OcrLanguageProfiles.recognitionRepository("sr", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("az-Cyrl", false) shouldBe prefix + "cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("uz-Cyrl", false) shouldBe prefix + "cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("uz-Latn", false) shouldBe prefix + "latin_PP-OCRv5_mobile_rec_onnx"
    }

    @Test
    fun `Paddle legacy Serbian codes are explicit and bare Serbian keeps the multilingual default`() {
        OcrLanguageProfiles.recognitionRepository("rs_latin", false) shouldBe prefix + "latin_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("rs_cyrillic", false) shouldBe prefix + "cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("sr", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
    }

    @Test
    fun `East Slavic languages use their dedicated recogniser`() {
        val expected = prefix + "eslav_PP-OCRv5_mobile_rec_onnx"
        listOf("ru", "uk", "be", "ru-Cyrl", "uk-Cyrl").forEach {
            OcrLanguageProfiles.recognitionRepository(it, false) shouldBe expected
        }
    }

    @Test
    fun `other official PP OCRv5 script families select their specialised recognisers`() {
        OcrLanguageProfiles.recognitionRepository("ko", false) shouldBe prefix + "korean_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("bg", false) shouldBe prefix + "cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("el", false) shouldBe prefix + "el_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("th", false) shouldBe prefix + "th_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("hi", false) shouldBe prefix + "devanagari_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ta", false) shouldBe prefix + "ta_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("te", false) shouldBe prefix + "te_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("kk", false) shouldBe prefix + "cyrillic_PP-OCRv5_mobile_rec_onnx"
    }

    @Test
    fun `the manga model reads Japanese pages only`() {
        OcrLanguageProfiles.usesMangaModel("ja") shouldBe true
        OcrLanguageProfiles.usesMangaModel("zh-Hant") shouldBe false
        val box = android.graphics.Rect(0, 0, 10, 10)
        OcrLanguageProfiles.usesMangaModel("auto", listOf(TextBlock(box, "こんにちは"))) shouldBe true
        OcrLanguageProfiles.usesMangaModel("auto", listOf(TextBlock(box, "清风观药引"))) shouldBe false
    }

    @Test
    fun `Manga profile is selected for Japanese and Chinese language tags or detected CJK text`() {
        OcrLanguageProfiles.prefersManga("ja") shouldBe true
        OcrLanguageProfiles.prefersManga("ja-JP") shouldBe true
        OcrLanguageProfiles.prefersManga("zh-Hant") shouldBe true
        OcrLanguageProfiles.prefersManga("japan") shouldBe true
        OcrLanguageProfiles.prefersManga("auto", listOf(TextBlock(android.graphics.Rect(0, 0, 10, 10), "こんにちは"))) shouldBe true
        OcrLanguageProfiles.prefersManga("auto", listOf(TextBlock(android.graphics.Rect(0, 0, 10, 10), "漢字"))) shouldBe true
        OcrLanguageProfiles.prefersManga("ar", listOf(TextBlock(android.graphics.Rect(0, 0, 10, 10), "سلام"))) shouldBe false
        OcrLanguageProfiles.prefersManga("en", listOf(TextBlock(android.graphics.Rect(0, 0, 10, 10), "Hello"))) shouldBe false
    }

    @Test
    fun `Latin family follows the published language list`() {
        val expected = prefix + "latin_PP-OCRv5_mobile_rec_onnx"
        listOf(
            "fr", "de", "es", "pt", "it", "tr", "id", "vi", "nl", "pl", "af", "ca",
            "uz", "az", "eu", "gl", "pi", "rs_latin",
        ).forEach { language ->
            val actual = OcrLanguageProfiles.recognitionRepository(language, false)
            assertEquals(expected, actual, "Unexpected PP-OCR recogniser for language=$language")
        }
    }

    @Test
    fun `Paddle legacy language aliases select the expected script family or default recogniser`() {
        OcrLanguageProfiles.recognitionRepository("korean", false) shouldBe prefix + "korean_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("japan", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("ch", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("chinese_cht", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("korean", true) shouldBe prefix + "korean_PP-OCRv5_mobile_rec_onnx"
    }

    @Test
    fun `English has a dedicated V5 head and CJK keeps the configured default`() {
        OcrLanguageProfiles.recognitionRepository("en", true) shouldBe prefix + "en_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ja", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("zh", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("auto", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("ja", true) shouldBe PaddleOcrMath.V5_DEFAULT_REC_REPO
    }

    @Test
    fun autoRoutesStronglyLatinPageEvidenceToTheLatinRecognizerOnly() {
        val english = listOf(
            TextBlock(android.graphics.Rect(0, 0, 100, 20), "AND STICK CLOSE TO"),
            TextBlock(android.graphics.Rect(0, 30, 80, 50), "boss"),
        )
        OcrLanguageProfiles.recognitionLanguage("auto", english) shouldBe "und-Latn"
        OcrLanguageProfiles.prefersLatin("auto", english) shouldBe true

        val shortYes = listOf(TextBlock(android.graphics.Rect(0, 60, 80, 80), "yes"))
        OcrLanguageProfiles.recognitionLanguage("auto", shortYes) shouldBe "und-Latn"
        OcrLanguageProfiles.prefersLatin("auto", shortYes) shouldBe true
        val shortNo = listOf(TextBlock(android.graphics.Rect(0, 60, 80, 80), "no"))
        OcrLanguageProfiles.recognitionLanguage("auto", shortNo) shouldBe "und-Latn"
        OcrLanguageProfiles.prefersLatin("auto", shortNo) shouldBe true

        val mixed = english + TextBlock(android.graphics.Rect(0, 90, 100, 120), "こんにちは")
        OcrLanguageProfiles.recognitionLanguage("auto", mixed) shouldBe "auto"
        OcrLanguageProfiles.prefersLatin("auto", mixed) shouldBe false
        OcrLanguageProfiles.recognitionLanguage("en", english) shouldBe "en"
    }
}
