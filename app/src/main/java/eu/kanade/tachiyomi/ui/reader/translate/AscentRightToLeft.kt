package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Ascent's reordering (`k2k`, `b2k`) for right-to-left scripts: the recogniser reads the line from
 * left to right, so the text comes out backwards except for Latin words and numbers.
 */
internal object AscentRightToLeft {
    private val keptRun = Regex(
        "[A-Za-z\u00C0-\u024F0-9\u0660-\u0669\u06F0-\u06F9]+" +
            "(?:(?:(?<=[0-9\u0660-\u0669\u06F0-\u06F9])[.,:/](?=[0-9\u0660-\u0669\u06F0-\u06F9])|" +
            "(?<=[A-Za-z\u00C0-\u024F])['-](?=[A-Za-z\u00C0-\u024F]))" +
            "[A-Za-z\u00C0-\u024F0-9\u0660-\u0669\u06F0-\u06F9]+)*",
    )
    private val latinLetter = Regex("[A-Za-z\u00C0-\u024F]")
    private const val OPENING = "()[]{}<>\u00AB\u00BB"
    private const val MIRRORED = ")(][}{><\u00BB\u00AB"

    private class Part(var text: String, val kept: Boolean)

    fun reorder(text: String): String {
        val parts = ArrayList<Part>()
        var last = 0
        for (match in keptRun.findAll(text)) {
            if (match.range.first > last) parts += Part(text.substring(last, match.range.first), false)
            val word = parts.getOrNull(parts.size - 2)
            // Latin words separated by one space stay in their own order.
            if (word != null && word.kept && parts.last().text == " " &&
                latinLetter.containsMatchIn(match.value) && latinLetter.containsMatchIn(word.text)
            ) {
                word.text = word.text + " " + match.value
                parts.removeAt(parts.size - 1)
            } else {
                parts += Part(match.value, true)
            }
            last = match.range.last + 1
        }
        if (last < text.length) parts += Part(text.substring(last), false)

        val out = StringBuilder(text.length)
        for (part in parts.asReversed()) {
            if (part.kept) {
                out.append(part.text)
            } else {
                for (c in part.text.reversed()) {
                    val at = OPENING.indexOf(c)
                    out.append(if (at >= 0) MIRRORED[at] else c)
                }
            }
        }
        return out.toString()
    }
}
// KMK <--
