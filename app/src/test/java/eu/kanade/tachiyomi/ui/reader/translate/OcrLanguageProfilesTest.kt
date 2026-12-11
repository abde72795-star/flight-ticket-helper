package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OcrLanguageProfilesTest {
    @Test
    fun `Arabic script languages use the Arabic family recogniser`() {
        val expected = "PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx"
        listOf("ar", "fa", "ug", "ur", "ps", "ku", "sd", "bal", "ar-SA").forEach {
            OcrLanguageProfiles.recognitionRepository(it, false) shouldBe expected
        }
    }

    @Test
    fun `East Slavic languages use their dedicated recogniser`() {
        val expected = "PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx"
        listOf("ru", "uk", "be").forEach {
            OcrLanguageProfiles.recognitionRepository(it, false) shouldBe expected
        }
    }

    @Test
    fun `other script families select their specialised recognisers`() {
        OcrLanguageProfiles.recognitionRepository("ko", false) shouldBe "PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("bg", false) shouldBe "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("el", false) shouldBe "PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("th", false) shouldBe "PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("hi", false) shouldBe "PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ta", false) shouldBe "PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("te", false) shouldBe "PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx"
    }

    @Test
    fun `Latin languages share the Latin recogniser`() {
        val expected = "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
        listOf("fr", "de", "es", "pt", "it", "tr", "id", "vi", "nl", "pl", "af", "ca", "uz", "rs_latin", "pi").forEach {
            OcrLanguageProfiles.recognitionRepository(it, false) shouldBe expected
        }
    }

    @Test
    fun `English has a dedicated V5 head while CJK uses the selected default`() {
        OcrLanguageProfiles.recognitionRepository("en", true) shouldBe "PaddlePaddle/en_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ja", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("zh", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("auto", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("ja", true) shouldBe PaddleOcrMath.V5_DEFAULT_REC_REPO
    }

    @Test
    fun `explicit script subtags select only compatible model families`() {
        OcrLanguageProfiles.recognitionRepository("ku-Arab", false) shouldBe "PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ku-Latn", false) shouldBe "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("sr-Latn", false) shouldBe "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("sr-Cyrl", false) shouldBe "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("rs_latin", false) shouldBe "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("rs_cyrillic", false) shouldBe "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("uz-Cyrl", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("ko-Latn", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("el-Grek", false) shouldBe "PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("hi-Deva", false) shouldBe "PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx"
    }

    @Test
    fun `language support reports unsupported script combinations`() {
        OcrLanguageProfiles.isSupportedLanguage("ku-Arab") shouldBe true
        OcrLanguageProfiles.isSupportedLanguage("ku-Latn") shouldBe true
        OcrLanguageProfiles.isSupportedLanguage("uz-Cyrl") shouldBe false
        OcrLanguageProfiles.isSupportedLanguage("ko-Latn") shouldBe false
        OcrLanguageProfiles.isSupportedLanguage("rs_cyrillic") shouldBe true
        OcrLanguageProfiles.isSupportedLanguage("rs_latin") shouldBe true
        OcrLanguageProfiles.isSupportedLanguage("he") shouldBe false
        OcrLanguageProfiles.isSupportedLanguage("auto") shouldBe true
        OcrLanguageProfiles.isSupportedLanguage("sr") shouldBe true
    }

    @Test
    fun `model catalogue and detected-script defaults are complete for exposed families`() {
        OcrLanguageProfiles.supportedLanguageCodes.containsAll(listOf("pi", "rs_cyrillic", "rs_latin", "ps", "ta", "te")) shouldBe true
        OcrLanguageProfiles.languageForScript(Script.ARABIC) shouldBe "ar"
        OcrLanguageProfiles.languageForScript(Script.CYRILLIC) shouldBe "rs_cyrillic"
        OcrLanguageProfiles.languageForScript(Script.HEBREW) shouldBe null
    }
}
