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

    fun clean(text: String): String {
        val withoutZeroWidth = text.replace('\u200B', ' ').replace('\uFEFF', ' ')
        val withoutWatermark = watermark.replace(withoutZeroWidth, " ")
        val withoutUrl = urls.replace(withoutWatermark, " ")
        val cleaned = whitespace.replace(withoutUrl, " ").trim()
        return cleaned.takeIf { value -> value.any(Char::isLetterOrDigit) }.orEmpty()
    }

    fun filter(blocks: List<TextBlock>): List<TextBlock> =
        blocks.mapNotNull { block ->
            clean(block.text).takeIf(String::isNotBlank)?.let { value ->
                if (value == block.text) block else block.copy(text = value)
            }
        }
}
