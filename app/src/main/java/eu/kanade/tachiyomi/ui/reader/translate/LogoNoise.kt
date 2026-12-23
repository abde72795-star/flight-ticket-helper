package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Finds the logo a scan site stamps on every panel ("ELFTOON" and the ".com" under it, read as "EL T0ON",
 * "Comy", "Con"). OCR reads it with low confidence and in many spellings, and each spelling used to cost a
 * translation request that came back unchanged and was rejected.
 *
 * A short, unsure line is logo noise when it is nearly the name of a known logo, nearly what an earlier page
 * showed to be a logo, or when it belongs to a group of at least [MIN_CLUSTER] similar short unsure lines on
 * the same page. Only lines in the page margin can be logos ([inMargin]); dialogue in the middle is never touched.
 * A lone ".com" misreading in the margin is dropped when [noise] is asked for [domainTails].
 */
internal object LogoNoise {
    const val MAX_CONFIDENCE = 0.7f
    const val MIN_KEY = 3
    const val MAX_KEY = 12
    const val MIN_CLUSTER = 3
    const val SAME_LOGO = 0.66f
    const val REMEMBERED = 0.75f
    /** Share of the page's shorter side, from each edge, that counts as margin. */
    const val MARGIN_SHARE = 0.15f
    private const val MEMORY_SIZE = 64
    private val seeds = listOf("ELFTOON")
    private val tlds = listOf("COM", "ORG", "NET", "CO", "IO", "ME", "CC", "XYZ", "SITE", "TOP")
    /** The ".com" under a logo, misread: COM, CON, COMM, COMY, COMN. Never a word such as COME, COMB or COW. */
    private val domainTail = Regex("^CO[MN][MNY]?$")
    private val siteName = Regex("^[\\p{L}\\d-]{3,}\\s?[.,]\\s?(\\p{L}{2,4})$")

    /** A site name with a misread domain ("MANGAYY.ORe"): a name, a dot, and nearly a known domain ending. */
    fun looksLikeSite(text: String): Boolean {
        val ending = siteName.matchEntire(text.trim())?.groupValues?.get(1)?.uppercase() ?: return false
        return tlds.any { it == ending || (it.length >= 3 && similarity(it, ending) >= SAME_LOGO) }
    }

    /** Letters and digits only, upper case, with the digits OCR confuses for letters turned back. */
    fun key(text: String): String = buildString {
        for (char in text) {
            when {
                char == '0' -> append('O')
                char == '1' -> append('I')
                char == '5' -> append('S')
                char.isLetterOrDigit() -> append(char.uppercaseChar())
            }
        }
    }

    /** Share of the longer key that both keys have in common, in order. */
    fun similarity(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var previous = IntArray(b.length + 1)
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            for (j in 1..b.length) {
                row[j] = if (a[i - 1] == b[j - 1]) previous[j - 1] + 1 else maxOf(previous[j], row[j - 1])
            }
            previous = row
        }
        return previous[b.length].toFloat() / maxOf(a.length, b.length)
    }

    /** Logo spellings seen on earlier pages, so a single one on a later page is recognised at once. */
    class Memory {
        private val keys = LinkedHashSet<String>()

        @Synchronized
        fun knows(key: String): Boolean = keys.any { similarity(it, key) >= REMEMBERED }

        @Synchronized
        fun remember(key: String) {
            keys.remove(key)
            keys.add(key)
            while (keys.size > MEMORY_SIZE) keys.remove(keys.first())
        }

        @Synchronized
        fun clear() = keys.clear()
    }

    /** Whether a box lies within [MARGIN_SHARE] of the shorter page side from any page edge. */
    fun inMargin(left: Int, top: Int, right: Int, bottom: Int, pageWidth: Int, pageHeight: Int): Boolean {
        val margin = MARGIN_SHARE * minOf(pageWidth, pageHeight)
        return minOf(left, top, pageWidth - right, pageHeight - bottom) <= margin
    }

    /** Indexes of the [lines] (text, confidence) that are logo noise; only lines for which [eligible] is true can be. */
    fun noise(
        lines: List<Pair<String, Float?>>,
        memory: Memory,
        domainTails: Boolean = false,
        eligible: (Int) -> Boolean = { true },
    ): Set<Int> {
        val candidates = ArrayList<Int>()
        val keys = HashMap<Int, String>()
        val found = HashSet<Int>()
        lines.forEachIndexed { index, (text, confidence) ->
            if (!eligible(index)) return@forEachIndexed
            if (looksLikeSite(text)) {
                found += index
                return@forEachIndexed
            }
            if (confidence == null || !confidence.isFinite() || confidence >= MAX_CONFIDENCE) return@forEachIndexed
            val key = key(text)
            if (key.length !in MIN_KEY..MAX_KEY) return@forEachIndexed
            if (domainTails && domainTail.matches(key)) {
                found += index
                return@forEachIndexed
            }
            candidates += index
            keys[index] = key
        }
        for (index in candidates) {
            val key = keys.getValue(index)
            if (seeds.any { similarity(it, key) >= SAME_LOGO } || memory.knows(key)) found += index
        }
        // Spellings that resemble each other, even through a third one ("Comm" - "Com" - "Con"), form a group.
        val grouped = HashSet<Int>()
        for (start in candidates) {
            if (start in found || !grouped.add(start)) continue
            val group = arrayListOf(start)
            var next = 0
            while (next < group.size) {
                val key = keys.getValue(group[next++])
                for (other in candidates) {
                    if (other !in found && other !in grouped && similarity(keys.getValue(other), key) >= SAME_LOGO) {
                        grouped += other
                        group += other
                    }
                }
            }
            if (group.size >= MIN_CLUSTER) found += group
        }
        found.forEach { index -> keys[index]?.let(memory::remember) }
        return found
    }
}
// KMK <--
