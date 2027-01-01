package eu.kanade.tachiyomi.ui.reader.translate

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

// KMK -->
/** Which page of which chapter a translation belongs to. Travels in the coroutine context, so no signature changes. */
class PageRef(val chapterId: Long, val index: Int) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PageRef>
}

/** One translated segment kept as context: what the page said and what it was turned into. */
class ContextLine(val source: String, val translation: String)

/**
 * What was already translated in the same chapter, kept so that a short page is translated with the story around it.
 * Nothing waits for it: a page is sent at once with whatever context exists, and at the start of a chapter with none.
 * Chapters never share context. A short page borrows the pages before it first, then the pages after it that were
 * already read, until it has about [TARGET_CHARS] characters to understand (the context is never translated again).
 */
class PageContext(private val maxChapters: Int = MAX_CHAPTERS) {
    private class Entry(val index: Int, val sequence: Long, val source: String, val translation: String)

    private val chapters = LinkedHashMap<Long, MutableList<Entry>>()
    private var sequence = 0L

    /** Keeps what [pairs] (source to translation) say for [ref]; a source already kept for that page is replaced. */
    @Synchronized
    fun record(ref: PageRef, pairs: List<Pair<String, String>>) {
        // KMK: scanlator credits (story, art, team) say nothing about the dialogue and mislead the next prompt.
        val kept = pairs.filter { it.first.isNotBlank() && it.second.isNotBlank() && !looksLikeCredit(it.first) }
        if (kept.isEmpty()) return
        val entries = chapters.remove(ref.chapterId) ?: ArrayList()
        chapters[ref.chapterId] = entries // most recently used chapter last
        while (chapters.size > maxChapters) chapters.remove(chapters.keys.first())
        for ((source, translation) in kept) {
            entries.removeAll { it.index == ref.index && it.source == source }
            entries += Entry(ref.index, sequence++, source, translation)
        }
        if (entries.size > MAX_ENTRIES) entries.subList(0, entries.size - MAX_ENTRIES).clear()
    }

    /**
     * The context for [texts] of [ref]: nothing when the chapter
     * has nothing yet; otherwise the nearest earlier lines, then later ones, up to the shortfall (at least [MIN_EXTRA_CHARS]), in reading order.
     */
    @Synchronized
    fun select(ref: PageRef, texts: List<String>, targetChars: Int = TARGET_CHARS): List<ContextLine> {
        val own = texts.sumOf { it.length }
        // A page with plenty of text still gets the nearest lines before it: names and who speaks carry over.
        val wanted = if (own >= targetChars) own + MIN_EXTRA_CHARS else targetChars
        val entries = chapters[ref.chapterId] ?: return emptyList()
        val ownSet = texts.toSet()
        val usable = entries.filter { !(it.index == ref.index && it.source in ownSet) }
        val before = usable.filter { it.index < ref.index || (it.index == ref.index) }
            .sortedWith(compareBy<Entry> { it.index }.thenBy { it.sequence })
        val after = usable.filter { it.index > ref.index }.sortedWith(compareBy<Entry> { it.index }.thenBy { it.sequence })
        var have = own
        val chosenBefore = ArrayList<Entry>()
        for (entry in before.asReversed()) {
            if (have >= wanted) break
            chosenBefore += entry
            have += entry.source.length
        }
        val chosenAfter = ArrayList<Entry>()
        for (entry in after) {
            if (have >= wanted) break
            chosenAfter += entry
            have += entry.source.length
        }
        val picked = (chosenBefore.asReversed() + chosenAfter).takeLastBounded()
        return picked.map { ContextLine(it.source, it.translation) }
    }

    // KMK -->
    /**
     * Ascent's lead-in (woh.m0): the last lines said just before [texts], from this page and the two before it.
     * A web translator gets them in the same request, ahead of the page's own text, and their answers are dropped.
     */
    @Synchronized
    fun leadIn(ref: PageRef, texts: List<String>): List<String> {
        val entries = chapters[ref.chapterId] ?: return emptyList()
        val own = texts.toSet()
        val lines = entries
            .filter { it.index in ref.index - LEAD_PAGES..ref.index && !(it.index == ref.index && it.source in own) }
            .sortedWith(compareBy<Entry> { it.index }.thenBy { it.sequence })
            .map { it.source }
            .takeLast(LEAD_LINES)
            .toMutableList()
        while (lines.isNotEmpty() && lines.sumOf { it.length } > LEAD_CHARS) lines.removeAt(0)
        return lines
    }
    // KMK <--

    private fun List<Entry>.takeLastBounded(): List<Entry> {
        var total = 0
        val out = ArrayDeque<Entry>()
        for (entry in asReversed()) {
            total += entry.source.length
            if (total > MAX_CONTEXT_CHARS && out.isNotEmpty()) break
            out.addFirst(entry)
        }
        return out
    }

    @Synchronized
    fun clear() {
        chapters.clear()
    }

    companion object {
        const val TARGET_CHARS = 100

        /** Context a page gets even when its own text is long. */
        const val MIN_EXTRA_CHARS = 200
        const val MAX_CONTEXT_CHARS = 400
        private const val LEAD_LINES = 3 // KMK
        private const val LEAD_CHARS = 300 // KMK
        private const val LEAD_PAGES = 2 // KMK
        private const val MAX_CHAPTERS = 3
        private const val MAX_ENTRIES = 300

        val shared = PageContext()

        // KMK -->
        private val CREDIT_WORDS = Regex(
            "\\b(story|art|author|original|translat\\w*|scan\\w*|team|credits?|proofread\\w*|editor|" +
                "typeset\\w*|clean\\w*)\\b",
            RegexOption.IGNORE_CASE,
        )

        /** A short line of scanlator credits ("STORY RA ART MOMOSE"): two credit words, or a clearly credit one. */
        internal fun looksLikeCredit(text: String): Boolean {
            if (text.length > 80) return false
            val words = CREDIT_WORDS.findAll(text).map { it.value.lowercase() }.toSet()
            return words.size >= 2 || words.any { it.startsWith("credit") || it.startsWith("translat") }
        }
        // KMK <--
    }
}
// KMK <--
