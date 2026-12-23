package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
/**
 * Google's batch endpoints, the ones Chrome itself uses to translate a page: one request carries every balloon and
 * the answer holds exactly one translation per balloon, in order. Nothing is glued together and cut apart again,
 * so no translation can slide into the neighbouring balloon (the failure of the marker method).
 */
internal object GoogleBatch {
    /** Chrome's page-translation service; the key is the public one Chrome ships with. */
    const val PAGE_API_URL = "https://translate-pa.googleapis.com/v1/translateHtml"
    const val PAGE_API_KEY = "AIzaSyATBXajvzQLTDHEQbcpq0Ihe0vWDHmO520"

    /** The dictionary extension's endpoint: any number of `q` values in one request. */
    const val DICT_URL = "https://translate.googleapis.com/translate_a/t"
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

    const val MAX_ITEMS = 30
    const val MAX_CHARS = 4_000
    const val MAX_GET_CHARS = 6_000

    /** The page service reads each text as HTML. */
    fun escapeHtml(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val entity = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")

    /** Turns the entities of an HTML answer back into characters; an unknown entity stays as it is. */
    fun unescapeHtml(text: String): String {
        if ('&' !in text) return text
        return entity.replace(text) { match ->
            val name = match.groupValues[1]
            when {
                name[0] == '#' -> {
                    val code = if (name.length > 1 && (name[1] == 'x' || name[1] == 'X')) {
                        name.substring(2).toIntOrNull(16)
                    } else {
                        name.substring(1).toIntOrNull()
                    }
                    if (code != null && code in 1..0x10FFFF && code !in 0xD800..0xDFFF) {
                        String(Character.toChars(code))
                    } else {
                        match.value
                    }
                }
                name == "amp" -> "&"
                name == "lt" -> "<"
                name == "gt" -> ">"
                name == "quot" -> "\""
                name == "apos" -> "'"
                name == "nbsp" -> " "
                else -> match.value
            }
        }
    }

    /** Indexes of the non-blank [texts], in groups that fit one request each. */
    fun groups(texts: List<String>, maxItems: Int = MAX_ITEMS, maxChars: Int = MAX_CHARS): List<List<Int>> {
        val groups = ArrayList<List<Int>>()
        var current = ArrayList<Int>()
        var chars = 0
        texts.forEachIndexed { index, text ->
            if (text.isBlank()) return@forEachIndexed
            val size = text.length + 16
            if (current.isNotEmpty() && (current.size >= maxItems || chars + size > maxChars)) {
                groups += current
                current = ArrayList()
                chars = 0
            }
            current += index
            chars += size
        }
        if (current.isNotEmpty()) groups += current
        return groups
    }

    /**
     * Stops asking an endpoint that failed [failuresToOpen] times in a row for [openMs]; the next endpoint is used
     * meanwhile. After that one more failure closes it again at once.
     */
    class Breaker(
        private val failuresToOpen: Int = 3,
        private val openMs: Long = 5 * 60_000L,
        private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    ) {
        private var failures = 0
        private var openUntil = 0L

        @Synchronized
        fun isOpen(): Boolean {
            if (openUntil == 0L) return false
            if (clock() >= openUntil) {
                openUntil = 0L
                failures = failuresToOpen - 1
                return false
            }
            return true
        }

        @Synchronized
        fun success() {
            failures = 0
            openUntil = 0L
        }

        @Synchronized
        fun failure() {
            failures++
            if (failures >= failuresToOpen) openUntil = clock() + openMs
        }
    }
}
// KMK <--
