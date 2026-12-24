package eu.kanade.tachiyomi.ui.reader.translate

/** Removes common scan-site noise while preserving short dialogue and multilingual text. */
internal object OcrTextSanitizer {
    private val watermark = Regex(
        """(?i)\b(?:read\s+first\s+at|read\s+more\s+at|read\s+online\s+at)\b[^\r\n]*""",
    )
    private val urls = Regex(
        """(?i)(?:https?://|www\.)[^\s]+|\b(?:[a-z0-9-]+\.)+(?:com|comm|net|org|io|co|info|xyz|site|online|app|me)\b(?:/[^\s]*)?""",
    )
    private val whitespace = Regex("""\s+""")

    // KMK -->
    /** The word "com" on its own (not "come", "comic", "welcom"): everything before it on that line is a site name. */
    private val comWord = Regex("""(?i)^.*(?<![\p{L}\p{N}])com(?![\p{L}\p{N}])[\s.,;:!?/]*""")

    /** A site name whose ".com" or ".org" was misread (".con", ".gom", ".corn", ".c0m", ".ORe"): the dot keeps ordinary words safe. */
    private val misreadCom = Regex(
        """(?i)^.*(?<![\p{L}\p{N}])[\p{L}\p{N}-]{3,}\.(?:con|gom|corn|c0m|or[ge])(?![\p{L}\p{N}])[\s.,;:!?/]*""",
    )
    // KMK <--

    fun clean(text: String): String {
        val withoutZeroWidth = text.replace('\u200B', ' ').replace('\uFEFF', ' ')
        val withoutWatermark = watermark.replace(withoutZeroWidth, " ")
        val withoutUrl = urls.replace(withoutWatermark, " ")
        // KMK -->
        // What a full address left behind (a site name read without its dot, "QIMANGA COM"): drop it up to the word.
        val withoutSiteName = withoutUrl.lines().joinToString("\n") { line -> misreadCom.replace(comWord.replace(line, ""), "") }
        // KMK <--
        val cleaned = whitespace.replace(withoutSiteName, " ").trim()
        return cleaned.takeIf { value -> value.any(Char::isLetterOrDigit) }.orEmpty()
    }

    fun filter(blocks: List<TextBlock>): List<TextBlock> =
        blocks.mapNotNull { block ->
            clean(block.text).takeIf(String::isNotBlank)?.let { value ->
                if (value == block.text) block else block.copy(text = value)
            }
        }
}
