package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import eu.kanade.tachiyomi.ui.reader.translate.AscentEdgeLook.Box
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Ascent's second reading of a doubtful text: which texts are read again, and which of the two readings
 * is kept.
 */
internal object AscentReread {

    enum class Reason {
        /** Read as columns, unsurely: the whole balloon is read again, enlarged. */
        COLUMNS,

        /** Hardly anything read in a large box: read again, enlarged. */
        THIN,

        /** Lettering left unread: only those places are read. */
        UNREAD,
    }

    class Reading(val text: String, val confidence: Float, val vertical: Boolean) {
        val letters = text.count { it.isLetterOrDigit() }
    }

    /** One line: its text and place, and how sure its reading is. */
    class Line(val text: String, val box: Box, val confidence: Float)

    /** [lines] after the new readings went in; [confidence] is the lowest of those taken. */
    class Merged(val lines: List<Line>, val taken: List<Line>, val confidence: Float)

    const val UNREAD_DENSITY = 0.3f

    fun classify(
        vertical: Boolean,
        chineseOrJapanese: Boolean,
        lines: List<Box>,
        lineHeight: Int,
        confidence: Float,
        length: Int,
        box: Box,
    ): Reason? {
        if (vertical && confidence < 0.5f) {
            if (!chineseOrJapanese) return Reason.COLUMNS
            // Columns whose lines came out as one wide row were cut wrongly.
            if (lines.size >= 3 && lines.count { it.height * 2 > it.width * 3 } >= 2) {
                val across = lines.maxOf { it.right } - lines.minOf { it.left }
                if (lines.any { it.width > it.height * 2 && it.width * 10 >= across * 7 }) return Reason.COLUMNS
            }
        }
        val h = max(1, lineHeight).toLong()
        val cells = box.width.toLong() * box.height / (h * h)
        return if (cells >= 8 && length * 2 < cells && confidence < 0.3f) Reason.THIN else null
    }

    /** Whether [new] replaces [old]; [language] is "zh", "ja", "ko" or another code. */
    fun accepts(reason: Reason, old: Reading, new: Reading, language: String): Boolean = when (reason) {
        Reason.COLUMNS ->
            !new.vertical && new.letters >= max(2, old.letters / 2) && new.confidence >= old.confidence + 0.1f
        Reason.THIN -> when {
            new.confidence < old.confidence -> false
            new.letters > old.letters -> true
            new.confidence < 0.75f || !inScript(new.text, language) -> false
            else -> {
                val before = fold(old.text)
                val after = fold(new.text)
                val close = before.isNotEmpty() && after.isNotEmpty() &&
                    common(before, after) * 3 >= max(before.length, after.length) * 2
                close || (new.letters * 2 >= old.letters && !similar(new.text, old.text))
            }
        }
        Reason.UNREAD -> {
            val before = fold(old.text)
            val after = fold(new.text)
            val longer = after.length > before.length || sameButVoicing(before, after)
            (longer || (inScript(new.text, language) && !inScript(old.text, language))) &&
                new.confidence >= 0.8f &&
                common(before, after) * 2 >= before.length
        }
    }

    /**
     * Whether a text whose new reading was refused stays as it was. An unsure text the second reading
     * does not confirm is noise. (Ascent also keeps vertical Korean or Latin shouts; that is left out.)
     */
    fun keepsRefused(reason: Reason, old: Reading, new: Reading, language: String): Boolean = when (reason) {
        Reason.UNREAD -> true
        Reason.COLUMNS -> false
        Reason.THIN -> {
            val same = old.text.filter { it.isLetterOrDigit() } == new.text.filter { it.isLetterOrDigit() }
            val sure = new.confidence >= 0.75f && inScript(new.text, language)
            old.letters > 0 && (same || (sure && similar(new.text, old.text)))
        }
    }

    /** Puts the readings of the places left unread into [lines]; null when none is taken. */
    fun merge(lines: List<Line>, readings: List<Line>, language: String): Merged? {
        val out = lines.toMutableList()
        val taken = ArrayList<Line>()
        for (reading in readings) {
            val overlapped = out.filter { covers(reading.box, it.box) }
            val takes = if (overlapped.isEmpty()) {
                takesBeside(reading)
            } else {
                takesOver(overlapped, reading, language)
            }
            if (!takes) continue
            val at = overlapped.firstOrNull()?.let { out.indexOf(it) } ?: out.size
            out.removeAll(overlapped)
            taken.removeAll(overlapped)
            out.add(min(at, out.size), reading)
            taken.add(reading)
        }
        if (taken.isEmpty()) return null
        return Merged(out, taken, taken.minOf { it.confidence })
    }

    /** At least three fifths of [line] lies in [reading]. */
    private fun covers(reading: Box, line: Box): Boolean {
        val shared = reading.within(line)
        return !shared.isEmpty &&
            shared.width.toLong() * shared.height * 5 >= line.width.toLong() * line.height * 3
    }

    private fun takesBeside(reading: Line): Boolean {
        if (reading.confidence < 0.8f) return false
        val letters = letters(reading.text)
        if (letters.length >= 2) return true
        val only = letters.singleOrNull() ?: return false
        return (isHan(only) || isKana(only) || isHangul(only)) && reading.confidence >= 0.95f
    }

    private fun takesOver(overlapped: List<Line>, reading: Line, language: String): Boolean {
        if (reading.confidence < 0.8f) return false
        val before = fold(overlapped.joinToString("") { it.text })
        val after = fold(reading.text)
        if (after.length > before.length && common(before, after) * 2 >= before.length) return true
        if (reading.confidence >= 0.85f && after.length == before.length && sameButVoicing(before, after)) return true
        // Lines read in the wrong script give way to a reading in the right one.
        return overlapped.all { wrongScript(it.text, language) } &&
            inScript(reading.text, language) &&
            after.length >= 2 &&
            before.isNotEmpty() &&
            common(before, after) * 2 >= before.length
    }

    /** Letters and digits in one form: small kana full size, long marks dropped. */
    fun fold(text: String): String = buildString {
        for (c in letters(text)) {
            if (c == 'ー' || c == 'っ' || c == 'ッ') continue
            val small = SMALL_KANA.indexOf(c)
            append(if (small >= 0) FULL_KANA[small] else c)
        }
    }

    private const val SMALL_KANA = "ぁぃぅぇぉゃゅょゎゕゖァィゥェォャュョヮヵヶ"
    private const val FULL_KANA = "あいうえおやゆよわかけアイウエオヤユヨワカケ"

    private fun letters(text: String) =
        Normalizer.normalize(text, Normalizer.Form.NFKC).filter { it.isLetterOrDigit() }

    /** The same letters but for voicing marks that only [new] has. */
    private fun sameButVoicing(old: String, new: String): Boolean {
        if (old.length != new.length || old == new) return false
        return old.indices.all {
            old[it] == new[it] || Normalizer.normalize(new[it].toString(), Normalizer.Form.NFD)[0] == old[it]
        }
    }

    /** Length of the longest common subsequence. */
    fun common(a: String, b: String): Int {
        val row = IntArray(b.length + 1)
        for (i in a.indices) {
            var diagonal = 0
            for (j in b.indices) {
                val above = row[j + 1]
                row[j + 1] = if (a[i] == b[j]) diagonal + 1 else max(above, row[j])
                diagonal = above
            }
        }
        return row[b.length]
    }

    /** Whether [new] reads much the same as [old]. */
    private fun similar(new: String, old: String): Boolean {
        val after = fold(new)
        val before = fold(old)
        if (after.isEmpty() || before.isEmpty()) return false
        if (after.length * 2 >= before.length && common(before, after) * 3 >= after.length * 2) return true
        val left = after.groupingBy { it }.eachCount().toMutableMap()
        var shared = 0
        for (c in before) {
            val count = left[c] ?: 0
            if (count > 0) {
                shared++
                left[c] = count - 1
            }
        }
        return shared * 3 >= before.length * 2
    }

    private fun isHan(c: Char) = c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0xF900..0xFAFF

    private fun isKana(c: Char) = c.code in 0x3040..0x30FF

    private fun isHangul(c: Char) = c.code in 0xAC00..0xD7A3 || c.code in 0x1100..0x11FF || c.code in 0x3130..0x318F

    private fun ofScript(c: Char, language: String) = when (language) {
        "zh" -> isHan(c)
        "ja" -> isHan(c) || isKana(c)
        "ko" -> isHangul(c)
        else -> Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN
    }

    /** Most of the letters are of [language]'s script. */
    fun inScript(text: String, language: String): Boolean {
        var letters = 0
        var matching = 0
        for (c in text) {
            if (!Character.isLetter(c)) continue
            letters++
            if (ofScript(c, language)) matching++
        }
        return letters > 0 && matching * 2 > letters
    }

    private fun wrongScript(text: String, language: String) =
        (language == "zh" || language == "ja" || language == "ko") &&
            text.any { it.isLetterOrDigit() } &&
            text.none { Character.isLetter(it) && ofScript(it, language) }
}
// KMK <--
