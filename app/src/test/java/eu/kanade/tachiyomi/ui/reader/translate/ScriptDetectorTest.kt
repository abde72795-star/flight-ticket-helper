package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ScriptDetectorTest {
    @Test
    fun `language tags resolve their explicit writing system`() {
        ScriptDetector.forLanguage("ku-Arab") shouldBe Script.ARABIC
        ScriptDetector.forLanguage("ku-Latn") shouldBe Script.LATIN
        ScriptDetector.forLanguage("sr-Cyrl") shouldBe Script.CYRILLIC
        ScriptDetector.forLanguage("sr-Latn") shouldBe Script.LATIN
        ScriptDetector.forLanguage("el-Grek") shouldBe Script.GREEK
        ScriptDetector.forLanguage("hi-Deva") shouldBe Script.DEVANAGARI
        ScriptDetector.forLanguage("ta") shouldBe Script.TAMIL
        ScriptDetector.forLanguage("te") shouldBe Script.TELUGU
        ScriptDetector.forLanguage("th") shouldBe Script.THAI
        ScriptDetector.forLanguage("he") shouldBe Script.HEBREW
    }

    @Test
    fun `Unicode classifier detects extended scripts from text itself`() {
        ScriptDetector.detect("مرحبا") shouldBe Script.ARABIC
        ScriptDetector.detect("Привет") shouldBe Script.CYRILLIC
        ScriptDetector.detect("Γειά") shouldBe Script.GREEK
        ScriptDetector.detect("नमस्ते") shouldBe Script.DEVANAGARI
        ScriptDetector.detect("தமிழ்") shouldBe Script.TAMIL
        ScriptDetector.detect("తెలుగు") shouldBe Script.TELUGU
        ScriptDetector.detect("ไทย") shouldBe Script.THAI
        ScriptDetector.detect("שלום") shouldBe Script.HEBREW
    }

    @Test
    fun `ML Kit is selected only for scripts supported by the bundled recognisers`() {
        ScriptDetector.isMlKitCompatible("en") shouldBe true
        ScriptDetector.isMlKitCompatible("ja") shouldBe true
        ScriptDetector.isMlKitCompatible("zh") shouldBe true
        ScriptDetector.isMlKitCompatible("ko") shouldBe true
        ScriptDetector.isMlKitCompatible("ar") shouldBe false
        ScriptDetector.isMlKitCompatible("ru") shouldBe false
        ScriptDetector.isMlKitCompatible("el") shouldBe false
        ScriptDetector.isMlKitCompatible("hi") shouldBe false
        ScriptDetector.isMlKitCompatible("th") shouldBe false
    }
}
