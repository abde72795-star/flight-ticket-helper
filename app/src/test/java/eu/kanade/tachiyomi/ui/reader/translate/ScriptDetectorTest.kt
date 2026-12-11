package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ScriptDetectorTest {
    @Test
    fun `language tags preserve script information for multilingual languages`() {
        ScriptDetector.forLanguage("ku-Arab") shouldBe Script.ARABIC
        ScriptDetector.forLanguage("ku-Latn") shouldBe Script.LATIN
        ScriptDetector.forLanguage("fa-Arab") shouldBe Script.ARABIC
        ScriptDetector.forLanguage("sr-Latn") shouldBe Script.LATIN
        ScriptDetector.forLanguage("sr-Cyrl") shouldBe Script.OTHER
        ScriptDetector.forLanguage("sr") shouldBe Script.OTHER
        ScriptDetector.forLanguage("uz-Cyrl") shouldBe Script.OTHER
        ScriptDetector.forLanguage("uz") shouldBe Script.LATIN
    }

    @Test
    fun `language aliases resolve supported bundled script recognisers`() {
        ScriptDetector.forLanguage("ja-JP") shouldBe Script.JAPANESE
        ScriptDetector.forLanguage("japan") shouldBe Script.JAPANESE
        ScriptDetector.forLanguage("ko-KR") shouldBe Script.KOREAN
        ScriptDetector.forLanguage("korean") shouldBe Script.KOREAN
        ScriptDetector.forLanguage("zh-Hant") shouldBe Script.CHINESE
        ScriptDetector.forLanguage("ch") shouldBe Script.CHINESE
        ScriptDetector.forLanguage("ar-SA") shouldBe Script.ARABIC
        ScriptDetector.forLanguage("en-US") shouldBe Script.LATIN
    }

    @Test
    fun `Hebrew is not misclassified as Arabic or Latin`() {
        ScriptDetector.forLanguage("he") shouldBe Script.OTHER
        ScriptDetector.forLanguage("yi") shouldBe Script.OTHER
    }

    @Test
    fun `Arabic presentation and extended code points remain right to left script`() {
        ScriptDetector.detect("سلام") shouldBe Script.ARABIC
        ScriptDetector.isArabicCodePoint(0x0870) shouldBe true
        ScriptDetector.isArabicCodePoint(0x10EC0) shouldBe true
    }
}
