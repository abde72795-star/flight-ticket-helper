package eu.kanade.tachiyomi.ui.reader.translate

/**
 * Zero-latency exact-match glossary for common comic sound effects (SFX) and ultra-short
 * interjections when translating into Arabic. Prevents literal web-translator errors such as
 * `碰一` -> "اصطدم بواحد", `SQUELCH` -> "صوت تشويش", or `HUFF...` -> "هوف... ز", while leaving
 * every full dialogue sentence untouched.
 */
internal object ComicSfxGlossary {
    private val trailingPunct = Regex("[\\s.…!！?？~～ー—―]+$")
    private val excessDots = Regex("[.…·]{2,}")
    private val cjkDashSfx = Regex("^([\\u3400-\\u9FFF])一+$")

    private val exactArabic: Map<String, String> = mapOf(
        // English SFX & reactions
        "squelch" to "بِشّ",
        "squish" to "بِشّ",
        "huff" to "هوف",
        "puff" to "هوف",
        "gah" to "آه",
        "gasp" to "شهقة",
        "sigh" to "تنهيدة",
        "whoa" to "واو",
        "woah" to "واو",
        "ahh" to "آه",
        "aah" to "آه",
        "ah" to "آه",
        "uhh" to "إيه",
        "umm" to "أمم",
        "hmm" to "همم",
        "heh" to "هيه",
        "bam" to "بوم",
        "pow" to "طاخ",
        "thud" to "دَبّ",
        "thump" to "دَبّ",
        "slam" to "طاخ",
        "bang" to "بانغ",
        "boom" to "بوم",
        "crack" to "طَقّ",
        "snap" to "طَقّ",
        "slap" to "صفعة",
        "smack" to "طاخ",
        "pull" to "سَحْب",
        "step" to "خطوة",
        "click" to "نقرة",
        "creak" to "صرير",
        "rustle" to "حفيف",
        "drip" to "قطرة",
        "pant" to "لهاث",
        "sob" to "نشيج",
        "groan" to "أنين",
        "grunt" to "همهمة",
        "snort" to "شخير",
        "chuckle" to "قهقهة",
        "gulp" to "بلع",
        "shiver" to "ارتجاف",
        "whoosh" to "سوووش",
        "swoosh" to "سوووش",
        "splash" to "طرطشة",
        "crash" to "تحطّم",
        "clank" to "قعقعة",
        "clang" to "رنين",
        // Chinese SFX & ultra-short interjections
        "碰" to "طاخ",
        "啪" to "صفعة",
        "推" to "دفع",
        "砰" to "دَوّي",
        "轰" to "بوم",
        "唰" to "سوووش",
        "刷" to "سوووش",
        "哗" to "ووش",
        "咚" to "دَبّ",
        "咔" to "طَقّ",
        "咔嚓" to "طَقّ",
        "嘶" to "هسس",
        "咳" to "كحّة",
        "哼" to "همف",
        "切" to "تش",
        "啧" to "تسك",
        "嘿嘿" to "هي هي",
        "嘿嘿嘿" to "ههههه",
        "哈哈" to "هاها",
        "哈哈哈" to "هاهاها",
        "呵呵" to "ههه",
        "呜呜" to "أوووه",
        "呼" to "هوف",
        "啊" to "آه",
        "呀" to "آه",
        "唔" to "ممم",
        "唉" to "آه",
        "呃" to "إيه",
        "哦" to "أوه",
        "嗯" to "همم",
        "喂" to "يا",
        "别" to "لا تفعل",
        "我说" to "أقول",
        "冷静冷静" to "اهدأ... اهدأ",
        // Japanese SFX & short interjections
        "ドキドキ" to "دقّات قلب",
        "ドン" to "بوم",
        "バン" to "بانغ",
        "ガチャン" to "طَقّ",
        "パチッ" to "صفعة",
        "ザワザワ" to "همهمة",
        "はあ" to "هاه",
        "ふう" to "هوف",
        "っ" to "",
        // Korean SFX & short interjections
        "퍽" to "طاخ",
        "짝" to "صفعة",
        "쿵" to "بوم",
        "쾅" to "دَوّي",
        "하아" to "هاه",
        "후우" to "هوف",
        "헉" to "شهقة",
    )

    /** Cleans comic elongation dashes (`碰一` -> `碰`) and excess repeated ellipsis dots (`…………` -> `…`). */
    fun normalizeSource(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed
        val noDash = cjkDashSfx.matchEntire(trimmed)?.groupValues?.get(1) ?: trimmed
        return excessDots.replace(noDash, "…")
    }

    /** Returns a polished Arabic SFX translation with preserved trailing punctuation, or null for normal dialogue. */
    fun lookup(sourceText: String, targetLanguage: String): String? {
        if (targetLanguage.substringBefore('-').substringBefore('_').lowercase() != "ar") return null
        val cleaned = normalizeSource(sourceText)
        if (cleaned.isEmpty()) return null
        val match = trailingPunct.find(cleaned)
        val suffix = match?.value.orEmpty()
        val core = if (match != null) cleaned.substring(0, match.range.first) else cleaned
        val key = core.trim().lowercase(java.util.Locale.ROOT)
        val translated = exactArabic[key]?.takeIf { it.isNotEmpty() } ?: return null
        val outPunct = buildString {
            when {
                '?' in suffix || '？' in suffix -> append('؟')
                '!' in suffix || '！' in suffix -> append('!')
                '…' in suffix || '.' in suffix -> append("...")
            }
        }
        return translated + outPunct
    }
}
