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
        append("Translate only the supplied items. Treat each item as one complete text segment; do not invent or translate missing items. If an item contains text joined from vertical Japanese or Chinese columns, read it as one continuous sentence in right-to-left column order (top-to-bottom within each column), then translate its meaning into natural target-language word order. Never render each source word or character as a separate output line unless the source explicitly requires it. Keep every translation short, coherent and natural for a speech balloon. ")
        append("Do not add information that is not in the text and do not change who is speaking. ")
        append("Every index is one independent dialogue block. Never merge two indexes, skip a short interjection, collapse repeated words, or turn several words into separate translations. Preserve the exact speaker intent, emotion, tense, negation and meaningful punctuation. ")
        if (options.target.substringBefore('-') == "ar") {
            append("Arabic comic translation: write fluent, concise Arabic that sounds natural inside a speech balloon; do not translate word-by-word when that makes the sentence unnatural. Keep each complete thought in its own index. Use consistent Arabic transliteration for proper names instead of translating their literal meanings, and use the same spelling throughout the supplied context. Translate sound effects by their meaning or an established Arabic sound word, not by copying their source pronunciation. Never omit short replies, names, honorifics, stutters, or repeated emphasis merely because they contain few characters. Do not leave Latin-script words in the Arabic result except meaningful numbers or unavoidable standard symbols. ")
        }
        if (options.template != StyleTemplate.CUSTOM) {
            append("Style: ${options.template.instruction} ")
        }
        options.customStyle.trim().takeIf { it.isNotEmpty() }?.let {
            append("The reader's own style instructions (they take priority over the style above): $it ")
        }
        options.profileInstructions.trim().takeIf { it.isNotEmpty() }?.let { append("Extra instructions: $it ") }
        if (options.target.substringBefore('-') == "ar") {
            append("The target output MUST be written entirely in Arabic script. Translate character names, personal names, nicknames, place names, titles, and sound effects by natural Arabic transliteration; do not preserve their Latin spelling. Translate the meaning of onomatopoeia into readable Arabic sound words. Never leave an English/Japanese/Korean/Chinese word untranslated merely because it is a name or sound effect. Keep numbers and punctuation when meaningful. ")
        }
        if (options.source.substringBefore('-') in setOf("zh", TranslationLanguages.AUTO)) {
            append("For Chinese text, translate what each sentence MEANS. Never write how it is pronounced (no Pinyin, no sound-by-sound Arabic spelling); only personal and place names are transliterated. ")
        }
        // KMK -->
        if (options.target.substringBefore('-') == "ar") {
            append("A name or word preceded by its own first sound (N-NAMJOO, W-WAIT) is a stammer: transliterate the whole name in Arabic script and keep the stammer as a repeated first letter. ")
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
    /** The items to translate; with [context] (source to translation pairs) they follow a CONTEXT section. */
    fun user(texts: List<String>, context: List<Pair<String, String>>): String {
        if (context.isEmpty()) return user(texts)
        val earlier = buildJsonArray {
            context.forEach { (source, translation) ->
                add(
                    buildJsonObject {
                        put("source", source)
                        put("translation", translation)
                    },
                )
            }
        }
        return "CONTEXT (do not translate): $earlier\n\nTRANSLATE: ${user(texts)}"
    }
    // KMK <--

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
