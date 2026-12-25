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

    /** Line art read as "CCCCCCCC" or "IIIIII". Screams and hums (AAAA, HHHH, MMMM, SSSS) are kept. */
    private val strokeNoise = Regex("""(?i)([cil|jktvx])\1{4,}[.,!?]*""")

    // KMK -->
    /**
     * A dot or screentone speck the recogniser guessed a glyph for. Joined to real dialogue it corrupts
     * the translation. An engine without a confidence score (null or 0) is never judged.
     */
    fun isSpeck(text: String, width: Int, height: Int, confidence: Float?): Boolean {
        if (confidence == null || confidence <= 0f) return false
        if (minOf(width, height) < MIN_GLYPH_PX && confidence < 0.5f) return true
        return confidence < 0.15f && text.count(Char::isLetterOrDigit) <= 2
    }

    private const val MIN_GLYPH_PX = 9

    /** The word "com" on its own (not "come", "comic", "welcom"): everything before it on that line is a site name. */
    private val comWord = Regex("""(?i)^.*(?<![\p{L}\p{N}])com(?![\p{L}\p{N}])[\s.,;:!?/]*""")

    /** A site name whose ".com" or ".org" was misread (".con", ".gom", ".corn", ".c0m", ".ORe"): the dot keeps ordinary words safe. */
    private val misreadCom = Regex(
        """(?i)^.*(?<![\p{L}\p{N}])[\p{L}\p{N}-]{3,}\.(?:con|gom|corn|c0m|or[ge])(?![\p{L}\p{N}])[\s.,;:!?/]*""",
    )
    // KMK <--

    // Scan-site and recruitment indicators are intentionally narrow to preserve ordinary dialogue.
    private val promotionalWatermarks = listOf(
        Regex("""(?i)^\s*(?:discover\s+more\s+chapter(?:s|ss)?\s+on|read\s+more\s+chapter(?:s|ss)?\s+at)\b.*$"""),
        Regex("""(?i)^\s*(?:we\s+are\s+recruiting|positions\s+available)\b.*$"""),
        Regex("""(?i)^\s*(?:(?:rtl\s+\d{1,2}[-–]\d{1,2}\s+)?(?:japanese|korean|chinese|english)\s+translators?|proofreaders?|editors?|recruiting)\b.*$"""),
        Regex("""(?i)^.*\b(?:join\s+us\s+to\s+work\s+on\s+big\s+titles|get\s+your\s+name\s*in\s+the\s+credits|use\s+fast\s+bots|your\s+breakthrough\s+starts\s+now)\b.*$"""),
        Regex("""(?i)^\s*[-–—]\s*we\s*are\s+wa(?:it|t)ing\s+(?:you|yo0|for\s+you)\b.*$"""),
        Regex("""(?i)^\s*(?:odscord|discord)\.(?:gg|68|6b|g9)/[^\s]*$"""),
    )
    private val compactManhwaDomain = Regex(
        """(?i)^\s*[a-z0-9-]*(?:manga|manhwa|mangamob|webtoon|comic)[a-z0-9-]*(?:com|comm|con|gom|net|org)\s*$""",
    )
    private val explicitWebsiteDomain = Regex(
        """(?i)\b[a-z0-9-]*(?:manga|manhwa|mangamob|webtoon|comic)[a-z0-9-]*\.(?:com|net|org)\b""",
    )
    private val standaloneReadAt = Regex("""(?i)^\s*read\s+at\s*$""")
    private val standaloneWeAre = Regex("""(?i)^\s*we\s+are\s*$""")
    private val recruitmentHeader = Regex("""(?is)\bwe\s+are\s*(?:/\s*)?recruiting\b""")
    private val recruitmentSignal = Regex(
        """(?i)\b(?:recruiting|positions\s+available|translators?|proofreaders?|editors?)\b""",
    )

    private fun isPromotionalLine(line: String): Boolean =
        compactManhwaDomain.matches(line) || promotionalWatermarks.any { it.matches(line) }

    private fun isWebsiteSignal(text: String): Boolean {
        val value = text.trim()
        val host = value.substringBeforeLast('.', "")
        val suffix = value.substringAfterLast('.', "").lowercase()
        val knownComicDomain = suffix in setOf("com", "net", "org") &&
            listOf("manga", "manhwa", "mangamob", "webtoon", "comic").any { token ->
                host.contains(token, ignoreCase = true)
            }
        return urls.containsMatchIn(value) || misreadCom.containsMatchIn(value) ||
            explicitWebsiteDomain.containsMatchIn(value) || compactManhwaDomain.matches(value) ||
            comWord.containsMatchIn(value) || knownComicDomain
    }

    fun clean(text: String): String {
        val withoutZeroWidth = text.replace('\u200B', ' ').replace('\uFEFF', ' ')
        if (strokeNoise.matches(withoutZeroWidth.trim())) return ""
        if (recruitmentHeader.containsMatchIn(withoutZeroWidth)) return ""
        val withoutWatermark = watermark.replace(withoutZeroWidth, " ")
        val withoutUrl = urls.replace(withoutWatermark, " ")
        // KMK -->
        // What a full address left behind (a site name read without its dot, "QIMANGA COM"): drop it up to the word.
        val withoutSiteName = withoutUrl.lines().mapNotNull { line ->
            val cleanedLine = misreadCom.replace(comWord.replace(line, ""), "").trim()
            cleanedLine.takeIf { it.isNotBlank() && !isPromotionalLine(it) }
        }.joinToString("\n")
        // KMK <--
        val cleaned = whitespace.replace(withoutSiteName, " ").trim()
        return cleaned.takeIf { value -> value.any(Char::isLetterOrDigit) }.orEmpty()
    }

    fun filter(blocks: List<TextBlock>): List<TextBlock> {
        val cleaned = blocks.map { clean(it.text) }
        return blocks.mapIndexedNotNull { index, block ->
            val value = cleaned[index]
            if (value.isBlank()) {
                null
            } else {
                // Keep the valid short phrase "READ AT" unless an adjacent detected URL proves it is a footer.
                val footerUrl = standaloneReadAt.matches(value) && blocks.indices.any { otherIndex ->
                    val other = blocks[otherIndex]
                    val horizontalOverlap = minOf(block.box.right, other.box.right) - maxOf(block.box.left, other.box.left)
                    val verticalGap = maxOf(0, maxOf(block.box.top, other.box.top) - minOf(block.box.bottom, other.box.bottom))
                    val blockHeight = block.box.bottom - block.box.top
                    val otherHeight = other.box.bottom - other.box.top
                    val adjacentInReadingOrder = otherIndex == index + 1
                    val near = adjacentInReadingOrder || (
                        horizontalOverlap > 0 &&
                            verticalGap <= maxOf(120, maxOf(blockHeight, otherHeight) * 2)
                        )
                    near && isWebsiteSignal(other.text)
                }
                // "WE ARE" is removed only when a nearby OCR block identifies a recruitment banner.
                val recruitmentFragment = standaloneWeAre.matches(value) && blocks.indices.any { otherIndex ->
                    otherIndex != index && run {
                        val other = blocks[otherIndex]
                        val horizontalOverlap = minOf(block.box.right, other.box.right) - maxOf(block.box.left, other.box.left)
                        val verticalGap = maxOf(0, maxOf(block.box.top, other.box.top) - minOf(block.box.bottom, other.box.bottom))
                        val blockHeight = block.box.bottom - block.box.top
                        val otherHeight = other.box.bottom - other.box.top
                        val adjacentInReadingOrder = otherIndex == index + 1
                        val near = adjacentInReadingOrder || (
                            horizontalOverlap > 0 &&
                                verticalGap <= maxOf(120, maxOf(blockHeight, otherHeight) * 2)
                            )
                        near && recruitmentSignal.containsMatchIn(other.text)
                    }
                }
                if (footerUrl || recruitmentFragment) null
                else if (value == block.text) block
                else block.copy(text = value)
            }
        }
    }
}
