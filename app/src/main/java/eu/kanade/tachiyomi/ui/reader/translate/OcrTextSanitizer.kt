package eu.kanade.tachiyomi.ui.reader.translate

/** Removes common scan-site noise while preserving short dialogue and multilingual text. */
internal object OcrTextSanitizer {
    private val watermark = Regex(
        """(?i)\b(?:read\s+first\s+at|read\s+more\s+at|read\s+online\s+at)\b[^\r\n]*""",
    )
    private val urls = Regex(
        """(?i)(?:https?://|www\.)[^\s]+|\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|co|info|xyz|site|online|app|me)\b(?:/[^\s]*)?""",
    )
    private val whitespace = Regex("""\s+""")

    // KMK -->
    /** The word "com" on its own (not "come", "comic", "welcom"): everything before it on that line is a site name. */
    private val comWord = Regex("""(?i)^.*(?<![\p{L}\p{N}])com(?![\p{L}\p{N}])[\s.,;:!?/]*""")

    /** A site name whose ".com" was misread (".con", ".gom", ".corn", ".c0m"): the dot keeps ordinary words safe. */
    private val misreadCom = Regex(
        """(?i)^.*(?<![\p{L}\p{N}])[\p{L}\p{N}-]{3,}\.(?:con|gom|corn|c0m)(?![\p{L}\p{N}])[\s.,;:!?/]*""",
    )

    // Scan-site noise Ascent strips before translating (woh). Its rules that also eat dialogue are narrowed here:
    // domains must be written without a comma, "baozi" and "tifan" need a site suffix, and a bare "...APP" stays.
    private val longTailUrls = Regex(
        """(?i)\b(?:[a-z0-9-]{3,}\.)+(?:cc|top|shop|tv|vip|fun|cn|kr|jp)\b(?:/[^\s]*)?""",
    )
    private val siteNames = Regex(
        """(?i)[a-z]*(?:colamang|cloudmer|qingman|gingman|newtok)[a-z]*(?:\s*[.,]\s*(?:com|net|org|cc|me|co|tv|app)\b)?""" +
            """|\b(?:baozi|tifan)(?:mh|manga|manhua|comics?)\b""",
    )
    private val asianAds = Regex(
        "(?:青漫|在看漫画|热辣漫画|熱辣漫畫|热辣漫|漫画in|瓜子漫|뉴토|웹툰왕국|웹툰사이트|包子漫|掃描二維碼|扫描二维码)\\s*[A-Za-z]{0,4}" +
            "|[观觀]看.{0,14}告.{0,2}少",
    )
    private val appDownload = Regex("""(?i)下[载載][^\n]{0,24}AP[PE]\s*$""")
    private val emptyBrackets = Regex("""[(（]\s*[)）]""")

    /** A domain somebody mentions inside a real sentence ("we met on example.com"), which Ascent keeps. */
    private val namedDomain = Regex(
        """(?i)\b(?:at|on|in|to|from|via|visit)\s+([a-z0-9-]{3,}\.(?:com|net|org|gg|io|co|me|tv|app|link)(?:/\S*)?)""",
    )
    private val latinWord = Regex("[A-Za-z]+")
    private const val SENTENCE_WORDS = 4
    private const val KEPT_DOMAIN = "\uE000"
    // KMK <--

    fun clean(text: String): String {
        // KMK -->
        val domain = namedDomain.find(text)?.groups?.get(1)
            ?.takeIf { latinWord.findAll(text.removeRange(it.range)).count() >= SENTENCE_WORDS }
            ?: return strip(text)
        return strip(text.replaceRange(domain.range, KEPT_DOMAIN)).replace(KEPT_DOMAIN, domain.value)
    }

    private fun strip(text: String): String {
        // KMK <--
        val withoutZeroWidth = text.replace('\u200B', ' ').replace('\uFEFF', ' ')
        val withoutWatermark = watermark.replace(withoutZeroWidth, " ")
        val withoutUrl = urls.replace(withoutWatermark, " ")
        // KMK -->
        // What a full address left behind (a site name read without its dot, "QIMANGA COM"): drop it up to the word.
        val withoutSiteName = withoutUrl.lines().joinToString("\n") { line -> misreadCom.replace(comWord.replace(line, ""), "") }
        val withoutAds = listOf(longTailUrls, siteNames, asianAds, appDownload, emptyBrackets)
            .fold(withoutSiteName) { value, noise -> noise.replace(value, " ") }
        // KMK <--
        val cleaned = whitespace.replace(withoutAds, " ").trim()
        return cleaned.takeIf { value -> value.any(Char::isLetterOrDigit) }.orEmpty()
    }

    // KMK -->
    private const val CROSS_MARKS = "十井卄廿丨一+×#＋＃|"

    /** Only strokes that hatching, window bars and sparkles are read as; drawn art, unless it sits in a bubble. */
    fun isCrossMarks(text: String): Boolean {
        val glyphs = text.filterNot(Char::isWhitespace)
        return glyphs.isNotEmpty() && glyphs.all { it in CROSS_MARKS }
    }
    // KMK <--

    fun filter(blocks: List<TextBlock>): List<TextBlock> =
        blocks.mapNotNull { block ->
            clean(block.text).takeIf(String::isNotBlank)?.let { value ->
                if (value == block.text) block else block.copy(text = value)
            }
        }
}
