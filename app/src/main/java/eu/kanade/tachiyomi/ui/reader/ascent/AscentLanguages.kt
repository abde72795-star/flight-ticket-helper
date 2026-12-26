package eu.kanade.tachiyomi.ui.reader.ascent

/**
 * Exact data model and key/folder rules from
 * PageTranslation.Languages in Ascent.
 */
internal data class AscentLanguages(
    val source: String,
    val target: String,
    val detected: Boolean,
    val lettering: String = "",
) {
    /**
     * Ascent folder:
     * - detected mode: target
     * - ordinary mode: source_to_target
     */
    val folder: String
        get() = if (detected) target else "${source}_to_${target}"

    /**
     * Ascent cache/translation key:
     * source>target, optionally followed by |lettering.
     */
    val key: String
        get() = buildString {
            append(source)
            append('>')
            append(target)
            if (lettering.isNotEmpty()) {
                append('|')
                append(lettering)
            }
        }
}
