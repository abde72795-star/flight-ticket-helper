package eu.kanade.tachiyomi.ui.reader.translate

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs

@Serializable
internal data class RepeatedTitleEntry(
    val normalizedText: String,
    val translated: String,
    val source: String,
    val target: String,
    val translatorSignature: String,
    val centerX: Float,
    val centerY: Float,
    val lastPageHash: String,
    val updatedAt: Long,
)

/** Series-scoped reuse for recurring short headings in a stable page region. */
internal object RepeatedTitleMemory {
    fun normalize(text: String): String = text.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    fun isCandidate(text: String, centerX: Float, centerY: Float): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty() || !centerX.isFinite() || !centerY.isFinite()) return false
        if (centerX !in 0f..1f || centerY !in 0f..1f) return false
        val visibleChars = normalized.count(Char::isLetterOrDigit)
        val words = normalized.split(' ').count { it.isNotBlank() }
        if (visibleChars !in 2..80 || words !in 1..12) return false
        val trimmed = text.trim()
        if (trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?")) return false
        return centerY <= 0.32f || centerY >= 0.78f || centerX <= 0.14f || centerX >= 0.86f
    }

    fun find(
        entries: MutableList<RepeatedTitleEntry>,
        text: String,
        centerX: Float,
        centerY: Float,
        source: String,
        target: String,
        translatorSignature: String,
        pageHash: String,
        now: Long = System.currentTimeMillis(),
    ): RepeatedTitleEntry? {
        if (!centerX.isFinite() || !centerY.isFinite() || centerX !in 0f..1f || centerY !in 0f..1f) return null
        val normalized = normalize(text)
        val x = centerX
        val y = centerY
        val index = entries.indexOfLast { entry ->
            entry.normalizedText == normalized && entry.source == source && entry.target == target &&
                entry.translatorSignature == translatorSignature && entry.lastPageHash != pageHash &&
                abs(entry.centerX - x) <= 0.08f && abs(entry.centerY - y) <= 0.08f &&
                entry.translated.isNotBlank()
        }
        if (index < 0) return null
        val found = entries[index].copy(lastPageHash = pageHash, updatedAt = now)
        entries[index] = found
        return found
    }

    fun remember(
        entries: MutableList<RepeatedTitleEntry>,
        text: String,
        translated: String,
        centerX: Float,
        centerY: Float,
        source: String,
        target: String,
        translatorSignature: String,
        pageHash: String,
        now: Long = System.currentTimeMillis(),
    ) {
        if (!centerX.isFinite() || !centerY.isFinite() || centerX !in 0f..1f || centerY !in 0f..1f) return
        val normalized = normalize(text)
        if (normalized.isBlank() || translated.isBlank()) return
        val x = centerX
        val y = centerY
        val existing = entries.indexOfLast { entry ->
            entry.normalizedText == normalized && entry.source == source && entry.target == target &&
                entry.translatorSignature == translatorSignature &&
                abs(entry.centerX - x) <= 0.08f && abs(entry.centerY - y) <= 0.08f
        }
        val value = RepeatedTitleEntry(normalized, translated, source, target, translatorSignature, x, y, pageHash, now)
        if (existing >= 0) entries[existing] = value else entries.add(value)
        if (entries.size > 256) {
            entries.sortByDescending { it.updatedAt }
            while (entries.size > 256) entries.removeAt(entries.lastIndex)
        }
    }
}
