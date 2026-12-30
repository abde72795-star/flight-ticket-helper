package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap

/**
 * The fastest reading level as Ascent runs it: ML Kit reads Latin pages, and PP-OCR reads Japanese, Korean and
 * Chinese ones. The script comes from the chosen language; on automatic from the pages already read, else from
 * the language of the manga's source (borne out by the reading), else from what ML Kit has just read.
 *
 * [readerFor] returns the PP-OCR engine for a language, or null while it cannot be used yet.
 */
internal class AscentScriptReadEngine(
    private val mlKit: OcrEngine,
    private val readerFor: (language: String) -> OcrEngine?,
    private val sourceLanguageOf: suspend (seriesId: Long) -> String?,
) : OcrEngine {

    override val id = "ascent-script-read-v1+${mlKit.id}"

    /** Series whose source language the reading did not bear out. */
    private val distrusted = ConcurrentHashMap.newKeySet<Long>()

    override suspend fun recognise(bitmap: Bitmap, sourceLanguage: String): List<TextBlock> {
        if (sourceLanguage != TranslationLanguages.AUTO) {
            return readWithPp(bitmap, sourceLanguage) ?: mlKit.recognise(bitmap, sourceLanguage)
        }
        val seriesId = currentCoroutineContext()[ScriptVoteScope]?.seriesId
        val settled = ScriptVote.settled(seriesId)
        val fromSource = if (settled == null && seriesId != null && seriesId !in distrusted) {
            scriptOfCode(sourceLanguageOf(seriesId))
        } else {
            null
        }
        val expected = settled?.takeIf { codeOf(it) != null } ?: fromSource
        if (expected != null) {
            val lines = readWithPp(bitmap, codeOf(expected)!!)
            if (!lines.isNullOrEmpty()) {
                when (AscentScriptCheck.bears(expected, lines.map { it.text })) {
                    AscentScriptCheck.Verdict.YES -> {
                        ScriptVote.record(seriesId, expected)
                        ScriptVote.noteText(seriesId)
                        return lines
                    }
                    AscentScriptCheck.Verdict.UNSURE -> return lines
                    else -> if (expected == fromSource) distrusted.add(seriesId!!) else ScriptVote.forget(seriesId)
                }
            }
        }

        val read = mlKit.recognise(bitmap, sourceLanguage)
        val found = cjkScript(read) ?: return read
        val again = readWithPp(bitmap, codeOf(found)!!)
        if (again.isNullOrEmpty()) return read
        val verdict = AscentScriptCheck.bears(found, again.map { it.text })
        val borne = verdict == AscentScriptCheck.Verdict.YES || verdict == AscentScriptCheck.Verdict.UNSURE
        return if (borne) again else read
    }

    /** Null when PP-OCR does not serve [language] yet, or failed. */
    private suspend fun readWithPp(bitmap: Bitmap, language: String): List<TextBlock>? {
        val reader = readerFor(language) ?: return null
        return try {
            reader.recognise(bitmap, language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "PP-OCR could not read a $language page; ML Kit reads it" }
            null
        }
    }

    private fun cjkScript(lines: List<TextBlock>): Script? {
        fun count(predicate: (Char) -> Boolean) = lines.sumOf { line -> line.text.count(predicate) }
        return when {
            count(ScriptVote::isHangul) >= ScriptVote.CJK_EVIDENCE -> Script.KOREAN
            count(ScriptVote::isKana) >= ScriptVote.CJK_EVIDENCE -> Script.JAPANESE
            count(ScriptVote::isHan) >= ScriptVote.CJK_EVIDENCE -> Script.CHINESE
            else -> null
        }
    }

    private fun scriptOfCode(language: String?): Script? =
        language?.let { ScriptVote.scriptFor(it) }?.takeIf { codeOf(it) != null }

    private fun codeOf(script: Script): String? = when (script) {
        Script.CHINESE -> "zh"
        Script.JAPANESE -> "ja"
        Script.KOREAN -> "ko"
        else -> null
    }
}
// KMK <--
