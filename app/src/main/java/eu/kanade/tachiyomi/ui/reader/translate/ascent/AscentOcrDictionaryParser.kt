package eu.kanade.tachiyomi.ui.reader.translate.ascent

/**
 * Direct port of Ascent t1k.m35686a().
 *
 * This intentionally is not a general YAML parser: Ascent finds the exact two-space
 * `character_dict:` line and consumes only its immediately following two-space list items.
 */
internal object AscentOcrDictionaryParser {

    fun parse(inferenceYaml: String): List<String>? {
        val lines = inferenceYaml.replace("\r\n", "\n").split('\n')
        val headerIndex = lines.indexOf(CHARACTER_DICTIONARY_HEADER)
        if (headerIndex < 0) return null

        val entries = ArrayList<String>()
        for (index in headerIndex + 1 until lines.size) {
            val line = lines[index]
            if (!line.startsWith(ENTRY_PREFIX)) break

            var value = line.substring(ENTRY_PREFIX.length).trim(' ')
            if (
                value.length >= 2 &&
                value.first() == SINGLE_QUOTE &&
                value.last() == SINGLE_QUOTE
            ) {
                value = value.substring(1, value.lastIndex).replace(DOUBLED_SINGLE_QUOTE, "'")
            }
            entries += value
        }
        return entries.takeIf { it.isNotEmpty() }
    }

    private const val CHARACTER_DICTIONARY_HEADER = "  character_dict:"
    private const val ENTRY_PREFIX = "  - "
    private const val SINGLE_QUOTE = '\''
    private const val DOUBLED_SINGLE_QUOTE = "''"
}
