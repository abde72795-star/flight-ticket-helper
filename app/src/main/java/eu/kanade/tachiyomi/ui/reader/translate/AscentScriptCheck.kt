package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/** Whether a reading bears out the script it was read in, with Ascent's thresholds (`prm.m33370b`). */
internal object AscentScriptCheck {

    enum class Verdict {
        /** The lettering is in the expected script. */
        YES,

        /** Too few letters to tell. */
        UNSURE,

        NO,

        /** Plainly Latin lettering. */
        LATIN,
    }

    private val WHITESPACE = Regex("\\s+")

    /** [texts] are the texts read; a repeated line counts once, so a repeated effect cannot decide alone. */
    fun bears(script: Script, texts: List<String>): Verdict {
        val seen = HashSet<String>()
        var latin = 0
        var han = 0
        var kana = 0
        var hangul = 0
        var length = 0
        for (line in texts.flatMap { it.split('\n') }) {
            if (!seen.add(line.replace(WHITESPACE, "").uppercase())) continue
            length += line.length
            for (c in line) {
                when {
                    isHan(c) -> han++
                    isKana(c) -> kana++
                    isHangul(c) -> hangul++
                    isLatin(c) -> latin++
                }
            }
        }
        if (latin >= 40 && (han + kana + hangul) * 4 <= latin) return Verdict.LATIN
        if (han + kana + hangul + latin < 12) return Verdict.UNSURE
        val borne = when (script) {
            Script.CHINESE -> han >= 12 && han * 100 >= length * 70 && (kana < 8 || kana * 2 < han + kana)
            Script.JAPANESE -> kana >= 8 && kana * 4 >= han + kana
            Script.KOREAN -> hangul >= 12 && hangul * 100 >= length * 60
            else -> false
        }
        return if (borne) Verdict.YES else Verdict.NO
    }

    private fun isHan(c: Char) = c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0xF900..0xFAFF
    private fun isKana(c: Char) = c.code in 0x3040..0x30FF
    private fun isHangul(c: Char) = c.code in 0xAC00..0xD7A3 || c.code in 0x1100..0x11FF || c.code in 0x3130..0x318F
    private fun isLatin(c: Char) =
        c in 'A'..'Z' || c in 'a'..'z' || (c.code in 0xC0..0x24F && c.code != 0xD7 && c.code != 0xF7)
}
// KMK <--
