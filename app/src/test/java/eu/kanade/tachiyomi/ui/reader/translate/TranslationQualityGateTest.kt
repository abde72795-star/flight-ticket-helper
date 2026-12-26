package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TranslationQualityGateTest {

    @Test
    fun `character names must be transliterated into Arabic letters`() {
        TranslationQualityGate.inspect("Sasuke", "Sasuke", "ar", "en").accepted shouldBe false
        TranslationQualityGate.inspect("Sasuke", "ساسكي", "ar", "en").accepted shouldBe true
    }

    @Test
    fun `sound effects must not remain in Latin script`() {
        TranslationQualityGate.inspect("BOOM!", "BOOM!", "ar", "en").accepted shouldBe false
        TranslationQualityGate.inspect("BOOM!", "بووم!", "ar", "en").accepted shouldBe true
    }

    @Test
    fun `Arabic sentences with untranslated Latin names are rejected`() {
        TranslationQualityGate.inspect(
            "Naruto, I will win.",
            "ناروتو سأفوز Naruto",
            "ar",
            "en",
        ).accepted shouldBe false
        TranslationQualityGate.inspect(
            "Naruto, I will win.",
            "ناروتو، سأفوز.",
            "ar",
            "en",
        ).accepted shouldBe true
    }

    @Test
    fun `empty provider output is rejected even when source and target languages match`() {
        TranslationQualityGate.inspect("hello", "", "en", "en").accepted shouldBe false
    }

    @Test
    fun `Japanese and Chinese names cannot remain in the Arabic result`() {
        TranslationQualityGate.inspect("ナルト", "ناروتو ナルト", "ar", "ja").accepted shouldBe false
        TranslationQualityGate.inspect("悟空", "غوكو", "ar", "zh").accepted shouldBe true
    }

    @Test
    fun `numeric fragments remain valid and existing Arabic is not retransliterated`() {
        TranslationQualityGate.inspect("12345", "12345", "ar", "en").accepted shouldBe true
        TranslationQualityGate.inspect("أهلاً بالعالم", "أهلاً بالعالم", "ar", TranslationLanguages.AUTO).accepted shouldBe true
    }

    @Test
    fun `retry prefers an accepted Arabic transliteration`() {
        TranslationQualityGate.choose("Sasuke", "Sasuke", "ساسكي", "ar", "en") shouldBe "ساسكي"
    }

    @Test
    fun `a translation that only keeps a couple of Latin letters is still drawn, a name left whole is not`() {
        val original = "I COULD IGNORE IT IN"
        TranslationQualityGate.inspect(original, "كنت أستطيع تجاهل IT في", "ar", "en").accepted shouldBe false
        TranslationQualityGate.usable(original, "كنت أستطيع تجاهل IT في", "ar", "en") shouldBe true
        TranslationQualityGate.usable("Naruto, I will win.", "ناروتو سأفوز Naruto", "ar", "en") shouldBe false
        TranslationQualityGate.usable("Sasuke", "Sasuke", "ar", "en") shouldBe false
        TranslationQualityGate.usable("hello", "", "ar", "en") shouldBe false
    }

    @Test
    fun `one stray letter is drawn without a second request`() {
        val original = "YOU SCORED H.13 ON YOUR VERY FIRST TEST"
        val translated = "لقد حصلت على H.13 في أول اختبار لك"
        TranslationQualityGate.usable(original, translated, "ar", "en") shouldBe true
        TranslationQualityGate.worthRetry(original, translated, "ar", "en") shouldBe false
        TranslationQualityGate.worthRetry(original, original, "ar", "en") shouldBe true
        TranslationQualityGate.usable("Hello", "Bonjour", "fr", "en") shouldBe true
    }

    @Test
    fun `a refusal is not a translation, but a character may apologise`() {
        val refusal = "أعتذر، لكنني لا أستطيع مساعدتك في هذا الأمر."
        TranslationQualityGate.inspect("CCCCCCCC", refusal, "ar", "en").accepted shouldBe false
        TranslationQualityGate.inspect("I'm sorry, I can't help you with this", refusal, "ar", "en").accepted shouldBe true
    }

    @Test
    fun `Chinese spelled out by its sound is rejected`() {
        TranslationQualityGate.inspect("你们快走吧", "تشي تشي تشي", "ar", "zh").accepted shouldBe false
        TranslationQualityGate.inspect("他的剑很强", "تا دي جيان تشيانغ تشن", "ar", "zh").accepted shouldBe true
        TranslationQualityGate.inspect("王天阳来了", "وانغ تيان يانغ تشن", "ar", "zh").accepted shouldBe false
        TranslationQualityGate.inspect("哈哈哈", "ها ها ها", "ar", "zh").accepted shouldBe true
    }

    // KMK -->
    @Test
    fun `amounts and units do not count as untranslated letters`() {
        TranslationQualityGate.inspect("ENHANCE ABILITY 10p", "تعزيز القدرة 10p", "ar", "en").accepted shouldBe true
        TranslationQualityGate.inspect("RANGE +1 20 G", "المدى +1 20 G", "ar", "en").accepted shouldBe true
        TranslationQualityGate.inspect("COLLECTION", "COLLECTION", "ar", "en").accepted shouldBe false
        TranslationQualityGate.inspect("GRAB 10p", "grab 10p", "ar", "en").accepted shouldBe false
    }
    // KMK <--
}
