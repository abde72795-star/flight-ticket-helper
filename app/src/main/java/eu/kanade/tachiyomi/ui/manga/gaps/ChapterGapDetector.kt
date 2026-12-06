package eu.kanade.tachiyomi.ui.manga.gaps

import kotlin.math.floor

// KMK -->
/** A chapter as the detector sees it: plain values only, so the logic is unit tested without Android. */
data class GapChapter(
    val number: Double,
    val name: String,
    val sourceName: String? = null,
)

enum class GapStatus {
    /** No chapter with this number in the list. Not proof that it exists. */
    PROBABLE_MISSING,

    /** Another linked source has a chapter with this number. */
    IN_OTHER_SOURCE,

    /** The numbering looks unreliable around here, so the gap may be a naming artefact. */
    UNCERTAIN,

    /** Searched in several sources that cover this range and none has it. */
    VERIFIED,
}

data class MissingChapter(
    val number: Int,
    val status: GapStatus,
    /** Sources that have this chapter (for [GapStatus.IN_OTHER_SOURCE]). */
    val foundIn: List<String> = emptyList(),
)

/**
 * Finds chapters that are probably missing from a chapter list.
 *
 * Number comparison alone is not trusted: decimals (50.5) never fill or create a gap, specials, intro and
 * outro chapters are ignored, numbers written only in the chapter name count, and an unreliable numbering
 * (many unnumbered chapters, restarts, huge jumps) marks the result [GapStatus.UNCERTAIN] instead of missing.
 */
object ChapterGapDetector {

    private val specialName = Regex(
        "\\b(special|extra|omake|bonus|intro|introduction|prologue|outro|epilogue|oneshot|one-shot|announcement|notice|illustration)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val nameNumber = Regex("(?:ch(?:apter|\\.)?|ep(?:isode|\\.)?|#)\\s*(\\d+)(?:\\.\\d+)?", RegexOption.IGNORE_CASE)

    private const val BIG_JUMP = 25
    private const val UNNUMBERED_RATIO = 0.2

    fun isSpecial(chapter: GapChapter) = specialName.containsMatchIn(chapter.name)

    /** Chapter number written in the name ("Chapter 51 - ..."), if any. */
    fun numberFromName(name: String): Int? = nameNumber.find(name)?.groupValues?.get(1)?.toIntOrNull()

    /** The whole numbers a chapter list covers, ignoring specials. */
    private fun covered(chapters: List<GapChapter>): Set<Int> {
        val result = mutableSetOf<Int>()
        chapters.forEach { chapter ->
            if (isSpecial(chapter)) return@forEach
            if (chapter.number >= 0) result += floor(chapter.number).toInt()
            numberFromName(chapter.name)?.let { result += it }
        }
        return result
    }

    fun detect(chapters: List<GapChapter>): List<MissingChapter> {
        val numbered = chapters.filter { !isSpecial(it) }
        if (numbered.isEmpty()) return emptyList()
        val have = covered(chapters)
        if (have.size < 2) return emptyList()

        val unnumbered = numbered.count { it.number < 0 && numberFromName(it.name) == null }
        val unreliable = unnumbered.toDouble() / numbered.size > UNNUMBERED_RATIO || hasRestart(numbered)

        val min = have.min()
        val max = have.max()
        val missing = (min..max).filter { it !in have }
        return missing.map { number ->
            val status = when {
                unreliable -> GapStatus.UNCERTAIN
                bigJumpAround(number, have) -> GapStatus.UNCERTAIN
                else -> GapStatus.PROBABLE_MISSING
            }
            MissingChapter(number, status)
        }
    }

    /**
     * Updates [gaps] with what other linked sources contain.
     * A gap found in another source becomes [GapStatus.IN_OTHER_SOURCE]; a gap that none of at least two
     * sources spanning the range has becomes [GapStatus.VERIFIED]; everything else is unchanged.
     */
    fun resolve(gaps: List<MissingChapter>, others: Map<String, List<GapChapter>>): List<MissingChapter> {
        if (others.isEmpty()) return gaps
        val coverage = others.mapValues { covered(it.value) }
        return gaps.map { gap ->
            val found = coverage.filter { gap.number in it.value }.keys.sorted()
            when {
                found.isNotEmpty() -> gap.copy(status = GapStatus.IN_OTHER_SOURCE, foundIn = found)
                gap.status == GapStatus.PROBABLE_MISSING && spanning(gap.number, coverage) -> {
                    gap.copy(status = GapStatus.VERIFIED)
                }
                else -> gap
            }
        }.distinctBy { it.number }
    }

    /** Chapter numbers of [other] that are missing from [own], in order and without duplicates. */
    fun importable(gap: MissingChapter, other: List<GapChapter>): List<GapChapter> = other
        .filter { !isSpecial(it) && (floor(it.number).toInt() == gap.number || numberFromName(it.name) == gap.number) }
        .distinctBy { it.number to it.name }
        .sortedBy { it.number }

    private fun spanning(number: Int, coverage: Map<String, Set<Int>>): Boolean =
        coverage.values.count { it.isNotEmpty() && it.min() < number && it.max() > number } >= 2

    private fun hasRestart(chapters: List<GapChapter>): Boolean {
        // Lists come newest first or oldest first; a restart is a drop to a small number after big ones either way.
        val numbers = chapters.map { it.number }.filter { it >= 0 }
        if (numbers.size < 3) return false
        var drops = 0
        var rises = 0
        numbers.zipWithNext().forEach { (a, b) ->
            if (b < a - 1) drops++
            if (b > a + 1) rises++
        }
        return minOf(drops, rises) > 1
    }

    private fun bigJumpAround(number: Int, have: Set<Int>): Boolean {
        val before = have.filter { it < number }.maxOrNull() ?: return false
        val after = have.filter { it > number }.minOrNull() ?: return false
        return after - before > BIG_JUMP
    }
}
// KMK <--
