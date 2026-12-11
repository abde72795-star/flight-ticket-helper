package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OcrLanguageProfilesTest {
    @Test
    fun `Arabic Persian and Urdu use the Arabic family recogniser`() {
        val expected = "PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx"
        listOf("ar", "fa", "ur", "ar-SA").forEach {
            OcrLanguageProfiles.recognitionRepository(it, mobileV5 = false) shouldBe expected
        }
    }

    @Test
    fun `script specific language heads are selected without changing engine mode`() {
        OcrLanguageProfiles.recognitionRepository("ko", false) shouldBe "PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ru", false) shouldBe "PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("el", false) shouldBe "PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("th", false) shouldBe "PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("hi", false) shouldBe "PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("ta", false) shouldBe "PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx"
        OcrLanguageProfiles.recognitionRepository("te", false) shouldBe "PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx"
    }

    @Test
    fun `Latin languages share the Latin recogniser`() {
        val expected = "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
        listOf("fr", "de", "es", "pt", "it", "tr", "id", "vi", "nl", "pl").forEach {
            OcrLanguageProfiles.recognitionRepository(it, false) shouldBe expected
        }
    }

    @Test
    fun `CJK and automatic language keep the selected profile default`() {
        OcrLanguageProfiles.recognitionRepository("ja", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("zh", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("auto", false) shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        OcrLanguageProfiles.recognitionRepository("ja", true) shouldBe PaddleOcrMath.V5_DEFAULT_REC_REPO
    }

    @Test
    fun `profile labels describe the recogniser route`() {
        OcrLanguageProfiles.profileLabel("ar") shouldBe "Arabic-family recogniser (PP-OCRv5)"
        OcrLanguageProfiles.profileLabel("ja") shouldBe "Default recogniser; choose PP-OCRv6 Manga for manga-specialised CJK"
    }
}
