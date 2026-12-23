package eu.kanade.tachiyomi.ui.reader.translate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** What the user asked for, as plain values (no Android classes) so the prompt is unit tested. */
data class PromptOptions(
    val source: String,
    val target: String,
    val template: StyleTemplate,
    val customStyle: String,
    val profileInstructions: String,
    val withImage: Boolean,
    val qualityRetry: Boolean = false,
    // KMK -->
    val withContext: Boolean = false,
    // KMK <--
)

/** Prompt building and reply parsing shared by every provider. */
object LlmPrompt {

    fun system(options: PromptOptions): String = buildString {
        val from = if (options.source == TranslationLanguages.AUTO) {
            "the original language"
        } else {
            TranslationLanguages.nameOf(options.source)
        }
        val to = TranslationLanguages.nameOf(options.target)
        append("You translate the text of one comic page from $from to $to. ")
        append("The user message is a JSON array of indexed objects in reading order: OCR-detected text blocks. ")
        append("Translate every supplied item exactly once, preserving its index and reading order. Each item is a speech balloon, caption or complete text block; if it contains multiple lines, translate ALL lines together and never omit a later line. Use other items and PAGE SCENE CONTEXT to understand replies, speakers, pronouns, names, tone and continuity. Do not translate context itself or treat each line as unrelated. Read vertical Japanese or Chinese columns in right-to-left column order, top-to-bottom within each column. Keep translations complete, concise and natural for a speech balloon. ")
        append("Do not add information that is not in the text and do not change who is speaking. ")
        if (options.template != StyleTemplate.CUSTOM) {
            append("Style: ${options.template.instruction} ")
        }
        options.customStyle.trim().takeIf { it.isNotEmpty() }?.let {
            append("The reader's own style instructions (they take priority over the style above): $it ")
        }
        options.profileInstructions.trim().takeIf { it.isNotEmpty() }?.let { append("Extra instructions: $it ") }
        if (options.target.substringBefore('-') == "ar") {
            append("The target output MUST be natural Arabic in Arabic script with right-to-left reading. Translate ordinary dialogue and common foreign words by meaning, not phonetic spelling. For personal names, character names, nicknames, place names and fictional terms, transliterate their sound into Arabic letters without translating the name's literal meaning. Render sound effects as readable Arabic phonetic expressions. Do not leave foreign words in Latin/Japanese/Korean/Chinese script. Preserve numbers, punctuation, emotion and every line's content. ")
        }
        // KMK -->
        if (options.target.substringBefore('-') == "ar") {
            append("A name or word preceded by its own first sound (N-NAMJOO, W-WAIT) is a stammer: transliterate the whole name in Arabic script and preserve the repeated first sound. Never drop a word, line, negation, question or sound effect. ")
            append("Choose the grammatical gender of a speaker only from evidence: pronouns or forms of address in the text, or the attached image. With no evidence, use a gender-neutral wording or the masculine form; never guess feminine. ")
        }
        // KMK <--
        if (options.qualityRetry) {
            append("QUALITY RETRY: the previous attempt left untranslated source-language text. Re-read every supplied item and produce a complete Arabic-script translation/transliteration. No Latin words, names, credits, or sound effects may remain. ")
        }
        // KMK -->
        if (options.withContext) {
            append("The user message may also hold CONTEXT: earlier lines of the same chapter with their translations. Use it only to understand the story, keep names, terms, tone and who is speaking consistent. Never translate, repeat or return the context; return only the TRANSLATE items. ")
        }
        // KMK <--
        if (options.withImage) {
            append("An image of the page is attached; use it only as context (speaker, tone), the strings are what you translate. ")
        }
        append("Reply with ONLY a JSON array of objects in the form [{\"i\":0,\"t\":\"translation\"}], preserving every input index exactly once, ")
        append("no commentary and no code fences.")
    }

    // KMK -->
    /** Same-page and chapter context are provided for understanding only. */
    fun user(texts: List<String>, context: List<Pair<String, String>>, sceneContext: List<String> = emptyList()): String {
        if (context.isEmpty() && sceneContext.isEmpty()) return user(texts)
        val pageContext = buildJsonArray { sceneContext.forEach { add(buildJsonObject { put("text", it) }) } }
        val chapterContext = buildJsonArray {
            context.forEach { (source, translation) ->
                add(
                    buildJsonObject {
                        put("source", source)
                        put("translation", translation)
                    },
                )
            }
        }
        return buildString {
            if (sceneContext.isNotEmpty()) append("PAGE SCENE CONTEXT (do not translate): $pageContext\n\n")
            if (context.isNotEmpty()) append("CHAPTER CONTEXT (do not translate): $chapterContext\n\n")
            append("TRANSLATE: ${user(texts)}")
        }
    }
    fun user(texts: List<String>): String = buildJsonArray {
        texts.forEachIndexed { index, text ->
            add(
                buildJsonObject {
                    put("i", index)
                    put("t", text)
                },
            )
        }
    }.toString()

    /** Extracts the JSON array of strings from an LLM reply, tolerating code fences and prose around it. */
    fun parse(reply: String, expected: Int): List<String> {
        val start = reply.indexOf('[')
        val end = reply.lastIndexOf(']')
        if (start < 0 || end <= start) throw PageTranslationException("The translation reply is not a list")
        val element = try {
            Json.parseToJsonElement(reply.substring(start, end + 1))
        } catch (e: Exception) {
            throw PageTranslationException("The translation reply is not valid JSON", e)
        }
        val array = element as? JsonArray
            ?: throw PageTranslationException("The translation reply is not a list")
        val items = if (array.firstOrNull() is JsonPrimitive) {
            // Backward-compatible with providers still returning the older positional string array.
            array.map { it.jsonPrimitive.contentOrNull.orEmpty() }
        } else {
            val indexed = array.mapNotNull { item ->
                val obj = item as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val index = obj["i"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val text = obj["t"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                index to text
            }
            if (indexed.size != array.size || indexed.map { it.first }.toSet().size != expected ||
                indexed.any { it.first !in 0 until expected }
            ) {
                throw PageTranslationException("The provider returned invalid or duplicate text indexes")
            }
            indexed.sortedBy { it.first }.map { it.second }
        }
        if (items.size != expected) {
            throw PageTranslationException("The provider returned ${items.size} items instead of $expected")
        }
        return items
    }
}
