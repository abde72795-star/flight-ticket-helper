package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentReaderPageIdentityTest {

    @Test
    fun languageCacheKeyMatchesSourceIncludingOnlyNonEmptyLetteringSuffix() {
        AscentPageTranslationLanguages(
            source = "ja",
            target = "ar",
            detected = false,
        ).key shouldBe "ja>ar"

        AscentPageTranslationLanguages(
            source = "ja",
            target = "ar",
            detected = true,
            lettering = "vertical",
        ).key shouldBe "ja>ar|vertical"
    }

    @Test
    fun languageFolderMatchesDetectedAndExplicitLanguageCases() {
        AscentPageTranslationLanguages(
            source = "ja",
            target = "ar",
            detected = true,
        ).folder shouldBe "ar"

        AscentPageTranslationLanguages(
            source = "ja",
            target = "ar",
            detected = false,
        ).folder shouldBe "ja_to_ar"
    }

    @Test
    fun pageIdAndPageCacheKeyMatchOriginalChapterPageByteIdentity() {
        AscentReaderPageIdentity.pageId(chapterId = 245L, pageIndex = 7) shouldBe "245:7"

        val image = byteArrayOf(1, 2, 3, 4, 5)
        AscentReaderPageIdentity.cacheKey(
            languages = AscentPageTranslationLanguages("ja", "ar", true, "rtl"),
            chapterId = 245L,
            pageIndex = 7,
            imageBytes = image,
        ) shouldBe "ja>ar|rtl:245:7:5"
    }
}
