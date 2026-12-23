package eu.kanade.tachiyomi.ui.reader.translate

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException // KMK
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray // KMK
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder // KMK

/**
 * No-key public web translation engines. Google and MyMemory accept grouped text;
 * the segment markers are checked before results are mapped back to OCR blocks.
 */
class GoogleWebTranslator(private val client: OkHttpClient) {

    // KMK -->
    // DeepL's free endpoint is asked without a fixed pause: it is slowed down only after it asked for that.
    private val deepLLimiter = Semaphore(DEEPL_PARALLEL)

    @Volatile
    private var deepLCooldownUntil = 0L

    private suspend fun deepLWaitTurn() {
        val wait = deepLCooldownUntil - System.currentTimeMillis()
        if (wait > 0L) delay(wait)
    }

    /** The pause DeepL asked for (Retry-After, at most 10 s), shared by every caller. */
    private fun deepLRateLimited(response: okhttp3.Response): Long {
        val asked = response.header("Retry-After")?.trim()?.toLongOrNull()?.times(1_000L)
        val pause = (asked ?: DEEPL_RETRY_DELAY_MS).coerceIn(500L, 10_000L)
        deepLCooldownUntil = System.currentTimeMillis() + pause
        return pause
    }
    // KMK <--

    suspend fun translate(texts: List<String>, source: String, target: String): List<String> = translateGoogle(texts, source, target)

    suspend fun translateMyMemory(texts: List<String>, source: String, target: String): List<String> {
        val result = arrayOfNulls<String>(texts.size)
        val groups = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var length = 0
        texts.indices.forEach { index ->
            val size = texts[index].toByteArray(Charsets.UTF_8).size + 24
            if (current.isNotEmpty() && length + size > MYMEMORY_MAX_QUERY_BYTES) {
                groups += current
                current = mutableListOf()
                length = 0
            }
            current += index
            length += size
        }
        if (current.isNotEmpty()) groups += current

        val limiter = Semaphore(MYMEMORY_PARALLEL)
        coroutineScope {
            groups.map { indexes ->
                async {
                    val groupTexts = indexes.map { texts[it] }
                    val translated = limiter.withPermit {
                        if (groupTexts.all { it.isBlank() }) {
                            groupTexts
                        } else {
                            translateMyMemoryGroup(groupTexts, source, target)
                        }
                    }
                    indexes.forEachIndexed { i, originalIndex -> result[originalIndex] = translated[i] }
                }
            }.awaitAll()
        }
        return result.mapIndexed { index, value -> value ?: texts[index] }
    }

    suspend fun translateDeepL(texts: List<String>, source: String, target: String): List<String> {
        if (texts.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var length = 0
        texts.indices.forEach { index ->
            val size = texts[index].length + 24
            if (current.isNotEmpty() && length + size > DEEPL_MAX_QUERY_CHARS) {
                groups += current
                current = mutableListOf()
                length = 0
            }
            current += index
            length += size
        }
        if (current.isNotEmpty()) groups += current

        val output = arrayOfNulls<String>(texts.size)
        for (indexes in groups) {
            val values = indexes.map { texts[it] }
            val translated = if (values.size == 1 || values.all { it.isBlank() }) {
                values.map { if (it.isBlank()) it else translateDeepLOne(it, source, target) }
            } else {
                val markers = values.indices.map { "ZXQKOMIKKU${it}QXZ" }
                val payload = values.indices.joinToString("\n") { "${values[it]}\n${markers[it]}" }
                val grouped = translateDeepLOne(payload, source, target)
                splitMarkedReply(grouped, markers) ?: values.map { value ->
                    if (value.isBlank()) value else translateDeepLOne(value, source, target)
                }
            }
            indexes.forEachIndexed { index, original -> output[original] = translated[index] }
        }
        return output.mapIndexed { index, value -> value ?: texts[index] }
    }

    /**
     * DeepL website frontend mode. The website URL is https://www.deepl.com/ar/translator;
     * its current no-key web request accepts an array of OCR text segments at oneshot-free.
     * This is deliberately separate from the legacy single-payload DeepL Web implementation.
     */
    suspend fun translateDeepLSiteWeb(texts: List<String>, source: String, target: String): List<String> {
        if (texts.isEmpty()) return emptyList()
        data class Piece(val originalIndex: Int, val text: String)
        val pieces = texts.flatMapIndexed { index, value ->
            if (value.isBlank()) emptyList() else value.chunked(DEEPL_SITE_MAX_CHARS).map { Piece(index, it) }
        }
        if (pieces.isEmpty()) return texts

        return deepLLimiter.withPermit { // KMK
            deepLWaitTurn() // KMK

            val payload = buildJsonObject {
                putJsonArray("text") { pieces.forEach { add(JsonPrimitive(it.text)) } }
                put("target_lang", deeplCode(target))
                if (source != TranslationLanguages.AUTO) put("source_lang", deeplCode(source))
            }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

            var translatedPieces: List<String>? = null
            for (attempt in 0..1) {
                val request = Request.Builder()
                    .url(DEEPL_WEB_URL)
                    .header("Accept", "application/json")
                    .header("Authorization", "None")
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .post(payload)
                    .build()
                val response = try {
                    client.newCall(request).await()
                } catch (e: IOException) {
                    throw PageTranslationException("Could not reach DeepL website translation", e)
                }
                val body = response.use { it.body.string() }
                if (response.code == 429 && attempt == 0) {
                    delay(deepLRateLimited(response)) // KMK
                    continue
                }
                if (!response.isSuccessful) {
                    throw PageTranslationException("DeepL website error (HTTP ${response.code})")
                }
                val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                    ?: throw PageTranslationException("DeepL website returned an unreadable answer")
                val values = root["translations"]?.jsonArray
                    ?: throw PageTranslationException("DeepL website returned no translations")
                if (values.size != pieces.size) {
                    throw PageTranslationException("DeepL website returned an incomplete text batch")
                }
                translatedPieces = values.map { item ->
                    item.jsonObject["text"]?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?: throw PageTranslationException("DeepL website returned an empty text segment")
                }
                break
            }
            val translated = translatedPieces
                ?: throw PageTranslationException("DeepL website translation was rate-limited")
            val grouped = Array(texts.size) { StringBuilder() }
            pieces.forEachIndexed { index, piece ->
                grouped[piece.originalIndex].append(translated[index])
            }
            texts.indices.map { index ->
                if (texts[index].isBlank()) texts[index] else grouped[index].toString()
            }
        }
    }

    private suspend fun translateDeepLOne(text: String, source: String, target: String): String =
        deepLLimiter.withPermit { // KMK
            deepLWaitTurn() // KMK

            val payload = buildJsonObject {
                putJsonArray("text") { add(JsonPrimitive(text)) }
                put("target_lang", deeplCode(target))
                if (source != TranslationLanguages.AUTO) put("source_lang", deeplCode(source))
            }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

            for (attempt in 0..1) {
                val request = Request.Builder()
                    .url(DEEPL_WEB_URL)
                    .header("Accept", "application/json")
                    .header("Authorization", "None")
                    .post(payload)
                    .build()
                val response = try {
                    client.newCall(request).await()
                } catch (e: IOException) {
                    throw PageTranslationException("Could not reach DeepL web translation", e)
                }
                val body = response.use { it.body.string() }
                if (response.code == 429 && attempt == 0) {
                    delay(deepLRateLimited(response)) // KMK
                    continue
                }
                if (!response.isSuccessful) {
                    throw PageTranslationException("DeepL web error (HTTP ${response.code})")
                }
                val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                    ?: throw PageTranslationException("DeepL returned an unreadable answer")
                return@withPermit root["translations"]?.jsonArray?.singleOrNull()
                    ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: throw PageTranslationException("DeepL returned an empty or incomplete batch")
            }
            throw PageTranslationException("DeepL web translation was rate-limited")
        }

    private fun deeplCode(language: String): String = TranslationProviderLanguageCodes.deepL(language)

    suspend fun translateYandex(texts: List<String>, source: String, target: String): List<String> =
        translateMarkedGroups(texts, YANDEX_MAX_QUERY_CHARS, YANDEX_PAUSE_MS) { payload ->
            translateYandexOne(payload, target)
        }

    suspend fun translateReverso(texts: List<String>, source: String, target: String): List<String> {
        val sourceCode = reversoCode(source)
            ?: throw PageTranslationException("Reverso needs an explicit supported source language")
        val targetCode = reversoCode(target)
            ?: throw PageTranslationException("Reverso does not support the selected target language")
        return translateMarkedGroups(texts, REVERSO_MAX_QUERY_CHARS, REVERSO_PAUSE_MS) { payload ->
            translateReversoOne(payload, sourceCode, targetCode)
        }
    }

    private suspend fun translateMarkedGroups(
        texts: List<String>,
        maxChars: Int,
        pauseMs: Long,
        translatePayload: suspend (String) -> String,
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var length = 0
        texts.indices.forEach { index ->
            val size = texts[index].length + 32
            if (current.isNotEmpty() && length + size > maxChars) {
                groups += current
                current = mutableListOf()
                length = 0
            }
            current += index
            length += size
        }
        if (current.isNotEmpty()) groups += current

        val output = arrayOfNulls<String>(texts.size)
        for ((groupIndex, indexes) in groups.withIndex()) {
            val values = indexes.map { texts[it] }
            val translated = if (values.size == 1 || values.all { it.isBlank() }) {
                values.map { if (it.isBlank()) it else translatePayload(it) }
            } else {
                val markers = values.indices.map { "ZXQKOMIKKU${it}QXZ" }
                val payload = values.indices.joinToString("\n") { "${values[it]}\n${markers[it]}" }
                val grouped = translatePayload(payload)
                val mapped = splitMarkedReply(grouped, markers)
                if (mapped != null) {
                    mapped
                } else {
                    values.map { value ->
                        if (value.isBlank()) {
                            value
                        } else {
                            delay(pauseMs)
                            translatePayload(value)
                        }
                    }
                }
            }
            indexes.forEachIndexed { i, original -> output[original] = translated[i] }
            if (groupIndex < groups.lastIndex) delay(pauseMs)
        }
        return output.mapIndexed { index, value -> value ?: texts[index] }
    }

    private fun splitMarkedReply(reply: String, markers: List<String>): List<String>? {
        val result = ArrayList<String>(markers.size)
        var remainder = reply
        markers.forEach { marker ->
            val position = remainder.indexOf(marker)
            if (position < 0) return null
            result += remainder.substring(0, position).trim()
            remainder = remainder.substring(position + marker.length).trimStart()
        }
        return result.takeIf { it.size == markers.size }
    }

    private suspend fun translateYandexOne(text: String, target: String): String {
        val form = FormBody.Builder()
            .add("text", text)
            .add("brandID", "int")
            .add("statLang", yandexCode(target))
            .add("targetLang", "auto")
            .add("locale", yandexCode(target))
            .add("clid", "2270494")
            .add("disable", "serp")
            .add("use_llm_srv", "0")
            .build()
        val request = Request.Builder()
            .url("https://api.browser.yandex.com/instaserp/translate")
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Accept", "application/json")
            .post(form)
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not reach Yandex Translate", e)
        }
        response.use {
            val body = it.body.string()
            if (!it.isSuccessful) throw PageTranslationException("Yandex Translate error (HTTP ${it.code})")
            val root = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull()
                ?: throw PageTranslationException("Yandex returned an unreadable answer")
            return root.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                ?.takeIf { value -> value.isNotBlank() }
                ?: throw PageTranslationException("Yandex returned no translated text")
        }
    }

    private suspend fun translateReversoOne(text: String, source: String, target: String): String {
        val body = buildJsonObject {
            put("source", text)
            put("direction", "$source-$target")
            put("deviceId", "0")
            put("uiLang", "en")
            put("origin", "chromeextension")
            put("accessToken", "")
            put("appId", "0")
        }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://cps.reverso.net/api2/TranslateText")
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Accept", "application/json")
            .post(body)
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not reach Reverso Translate", e)
        }
        response.use {
            val responseBody = it.body.string()
            if (!it.isSuccessful) throw PageTranslationException("Reverso error (HTTP ${it.code})")
            val root = runCatching { Json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
                ?: throw PageTranslationException("Reverso returned an unreadable answer")
            val success = root["success"]?.jsonPrimitive?.contentOrNull
            if (success == "false" || root["error"]?.jsonPrimitive?.contentOrNull == "true") {
                throw PageTranslationException("Reverso could not translate this language pair")
            }
            return root["translation"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { value -> value.isNotBlank() }
                ?: throw PageTranslationException("Reverso returned no translated text")
        }
    }

    private fun yandexCode(language: String): String = TranslationProviderLanguageCodes.yandex(language)

    private fun reversoCode(language: String): String? =
        language.takeIf { it in setOf("en", "fr", "de", "es", "it", "ru") }

    private suspend fun translateGoogle(texts: List<String>, source: String, target: String): List<String> {
        if (texts.isEmpty()) return emptyList()
        // KMK -->
        translateBatched(texts, source, target)?.let { return it }
        // KMK <--
        val groups = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var length = 0
        texts.indices.forEach { index ->
            val size = texts[index].length + 32
            if (current.isNotEmpty() && length + size > GOOGLE_MAX_QUERY_CHARS) {
                groups += current
                current = mutableListOf()
                length = 0
            }
            current += index
            length += size
        }
        if (current.isNotEmpty()) groups += current

        val output = arrayOfNulls<String>(texts.size)
        groups.forEach { indexes ->
            val values = indexes.map { texts[it] }
            val translated = if (values.size == 1 || values.all { it.isBlank() }) {
                values.map { if (it.isBlank()) it else translateOne(it, source, target) }
            } else {
                translateGrouped(values, source, target) ?: translateIndividually(values, source, target)
            }
            indexes.forEachIndexed { i, original -> output[original] = translated[i] }
        }
        return output.mapIndexed { index, value -> value ?: texts[index] }
    }

    // KMK -->
    private val pageApiBreaker = GoogleBatch.Breaker()
    private val dictBreaker = GoogleBatch.Breaker()

    /** Which Google route answered last ("page-api", "dictionary" or "legacy"); shown in the diagnostics. */
    @Volatile
    var lastRoute: String = ""
        private set

    /**
     * One request per group of balloons with one answer per balloon: Chrome's page service first, then the
     * dictionary endpoint. Null when both failed, and the older marker method answers instead.
     */
    private suspend fun translateBatched(texts: List<String>, source: String, target: String): List<String>? {
        val groups = GoogleBatch.groups(texts)
        if (groups.isEmpty()) return texts
        askInGroups(pageApiBreaker, texts, groups) { values -> hedge.run { askPageApi(values, source, target) } }
            ?.let { lastRoute = "page-api"; return it }
        askInGroups(dictBreaker, texts, groups) { values -> hedge.run { askDictionary(values, source, target) } }
            ?.let { lastRoute = "dictionary"; return it }
        lastRoute = "legacy"
        return null
    }

    private suspend fun askInGroups(
        breaker: GoogleBatch.Breaker,
        texts: List<String>,
        groups: List<List<Int>>,
        ask: suspend (List<String>) -> List<String>,
    ): List<String>? {
        if (breaker.isOpen()) return null
        return try {
            val output = arrayOfNulls<String>(texts.size)
            val limiter = Semaphore(MAX_PARALLEL)
            coroutineScope {
                groups.map { indexes ->
                    async {
                        limiter.withPermit {
                            val answers = ask(indexes.map { texts[it] })
                            indexes.forEachIndexed { i, original -> output[original] = answers[i] }
                        }
                    }
                }.awaitAll()
            }
            breaker.success()
            output.mapIndexed { index, value -> value ?: texts[index] }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            breaker.failure()
            null
        }
    }

    private suspend fun fetchBody(request: Request): String {
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not reach Google Translate. Check the connection", e)
        }
        return response.use {
            val body = it.body.string()
            when {
                it.code == TOO_MANY -> throw PageTranslationException("Google is limiting requests. Try again later")
                !it.isSuccessful -> throw PageTranslationException("Google Translate error (HTTP ${it.code})")
            }
            body
        }
    }

    private fun answerText(element: kotlinx.serialization.json.JsonElement?): String? {
        val primitive = (element as? JsonArray)?.firstOrNull() ?: element
        return (primitive as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    private suspend fun askPageApi(values: List<String>, source: String, target: String): List<String> {
        val body = buildJsonArray {
            add(
                buildJsonArray {
                    add(buildJsonArray { values.forEach { add(JsonPrimitive(GoogleBatch.escapeHtml(it))) } })
                    add(JsonPrimitive(code(source)))
                    add(JsonPrimitive(code(target)))
                },
            )
            add(JsonPrimitive("te_lib"))
        }.toString().toRequestBody("application/json+protobuf".toMediaType())
        val request = Request.Builder()
            .url(GoogleBatch.PAGE_API_URL)
            .header("User-Agent", GoogleBatch.USER_AGENT)
            .header("X-Goog-Api-Key", GoogleBatch.PAGE_API_KEY)
            .post(body)
            .build()
        val root = runCatching { Json.parseToJsonElement(fetchBody(request)).jsonArray }.getOrNull()
            ?: throw PageTranslationException("Google page translation sent an unreadable answer")
        val answers = root.firstOrNull() as? JsonArray
        if (answers == null || answers.size != values.size) {
            throw PageTranslationException("Google page translation returned ${answers?.size} results for ${values.size} texts")
        }
        return answers.mapIndexed { index, element ->
            val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw PageTranslationException("Google page translation returned no text for item $index")
            GoogleBatch.unescapeHtml(text).ifBlank { values[index] }
        }
    }

    private suspend fun askDictionary(values: List<String>, source: String, target: String): List<String> {
        val base = "${GoogleBatch.DICT_URL}?client=dict-chrome-ex&sl=${code(source)}&tl=${code(target)}"
        val encoded = values.joinToString("") { "&q=" + URLEncoder.encode(it, "UTF-8") }
        val request = if (base.length + encoded.length <= GoogleBatch.MAX_GET_CHARS) {
            Request.Builder().url(base + encoded).header("User-Agent", GoogleBatch.USER_AGENT).build()
        } else {
            val form = FormBody.Builder().also { builder -> values.forEach { builder.add("q", it) } }.build()
            Request.Builder().url(base).header("User-Agent", GoogleBatch.USER_AGENT).post(form).build()
        }
        val root = runCatching { Json.parseToJsonElement(fetchBody(request)).jsonArray }.getOrNull()
            ?: throw PageTranslationException("Google sent an unreadable answer")
        if (root.size != values.size) {
            throw PageTranslationException("Google returned ${root.size} results for ${values.size} texts")
        }
        return root.mapIndexed { index, element ->
            (answerText(element) ?: throw PageTranslationException("Google returned no text for item $index"))
                .ifBlank { values[index] }
        }
    }
    // KMK <--

    private suspend fun translateGrouped(texts: List<String>, source: String, target: String): List<String>? {
        val markers = texts.indices.map { "ZXQKOMIKKU${it}QXZ" }
        val payload = texts.indices.joinToString("\n") { "${texts[it]}\n${markers[it]}" }
        val translated = translateOne(payload, source, target)
        val parts = ArrayList<String>(texts.size)
        var remainder = translated
        markers.forEach { marker ->
            val markerIndex = remainder.indexOf(marker)
            if (markerIndex < 0) return null
            parts += remainder.substring(0, markerIndex).trim()
            remainder = remainder.substring(markerIndex + marker.length).trimStart()
        }
        return parts.takeIf { it.size == texts.size }
    }

    private suspend fun translateIndividually(texts: List<String>, source: String, target: String): List<String> = coroutineScope {
        val limiter = Semaphore(MAX_PARALLEL)
        texts.map { text ->
            async { if (text.isBlank()) text else limiter.withPermit { translateOne(text, source, target) } }
        }.awaitAll()
    }

    private suspend fun translateMyMemoryGroup(texts: List<String>, source: String, target: String): List<String> {
        if (texts.size == 1) return listOf(translateMyMemoryOne(texts.single(), source, target))
        val markers = texts.indices.map { "ZXQKOMIKKU${it}QXZ" }
        val payload = texts.indices.joinToString("\n") { "${texts[it]}\n${markers[it]}" }
        return try {
            val translated = translateMyMemoryOne(payload, source, target)
            val parts = ArrayList<String>(texts.size)
            var remainder = translated
            markers.forEach { marker ->
                val markerIndex = remainder.indexOf(marker)
                if (markerIndex < 0) throw MarkerLostException()
                parts += remainder.substring(0, markerIndex).trim()
                remainder = remainder.substring(markerIndex + marker.length).trimStart()
            }
            parts
        } catch (_: MarkerLostException) {
            coroutineScope {
                val limiter = Semaphore(MYMEMORY_PARALLEL)
                texts.map { text ->
                    async { if (text.isBlank()) text else limiter.withPermit { translateMyMemoryOne(text, source, target) } }
                }.awaitAll()
            }
        }
    }

    private class MarkerLostException : Exception()

    // KMK -->
    /** A stalled or dropped connection costs about a second, not the socket timeout: see [HedgedCall]. */
    private val hedge = HedgedCall()

    private suspend fun translateOne(text: String, source: String, target: String): String =
        hedge.run { fetchOne(text, source, target) }
    // KMK <--

    private suspend fun fetchOne(text: String, source: String, target: String): String {
        val request = Request.Builder().url(buildUrl(text, source, target)).build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not reach Google Translate. Check the connection", e)
        }
        response.use {
            val body = it.body.string()
            when {
                it.code == TOO_MANY -> throw PageTranslationException("Google is limiting requests. Try again later")
                !it.isSuccessful -> throw PageTranslationException("Google Translate error (HTTP ${it.code})")
            }
            return parse(body, text)
        }
    }

    private suspend fun translateMyMemoryOne(text: String, source: String, target: String): String {
        if (text.toByteArray(Charsets.UTF_8).size > MYMEMORY_MAX_QUERY_BYTES) {
            throw PageTranslationException("MyMemory free requests are limited to about 500 characters per query")
        }
        val url = "https://api.mymemory.translated.net/get".toHttpUrl().newBuilder()
            .addQueryParameter("q", text)
            .addQueryParameter("langpair", "${code(source)}|${code(target)}")
            .build()
        val response = try {
            client.newCall(Request.Builder().url(url).header("User-Agent", "Komikku-Reader/1.0").build()).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not reach MyMemory. Check the connection", e)
        }
        response.use {
            val body = it.body.string()
            if (!it.isSuccessful) throw PageTranslationException("MyMemory error (HTTP ${it.code})")
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: throw PageTranslationException("MyMemory sent an unreadable answer")
            val status = root["responseStatus"]?.jsonPrimitive?.contentOrNull
            if (status != null && status != "200") {
                val detail = root["responseDetails"]?.jsonPrimitive?.contentOrNull
                throw PageTranslationException(detail ?: "MyMemory free quota or service limit reached")
            }
            // KMK -->
            // MyMemory is a shared memory of human translations: for a short text it can answer with an unrelated
            // sentence somebody once saved ("KISS." -> a pension notice). Its own match score tells those apart.
            val match = root["responseData"]?.jsonObject?.get("match")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            if (match != null && match < MYMEMORY_MIN_MATCH) {
                throw PageTranslationException("MyMemory answer is not a reliable match for this text")
            }
            // KMK <--
            return root["responseData"]?.jsonObject?.get("translatedText")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: throw PageTranslationException("MyMemory returned no translated text")
        }
    }

    companion object {
        private const val MAX_PARALLEL = 3
        private const val MYMEMORY_PARALLEL = 2
        private const val TOO_MANY = 429
        private const val GOOGLE_MAX_QUERY_CHARS = 3500
        private const val MYMEMORY_MAX_QUERY_BYTES = 450
        private const val MYMEMORY_MIN_MATCH = 0.5 // KMK
        private const val YANDEX_MAX_QUERY_CHARS = 4500
        private const val REVERSO_MAX_QUERY_CHARS = 4500
        private const val DEEPL_MAX_QUERY_CHARS = 4500
        private const val DEEPL_SITE_MAX_CHARS = 5000
        private const val DEEPL_PARALLEL = 2 // KMK
        private const val DEEPL_RETRY_DELAY_MS = 3_000L
        private const val DEEPL_WEB_URL = "https://oneshot-free.www.deepl.com/v1/translate"
        private const val YANDEX_PAUSE_MS = 750L
        private const val REVERSO_PAUSE_MS = 600L
        private const val BROWSER_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36"

        fun code(language: String): String = TranslationProviderLanguageCodes.google(language)

        fun buildUrl(text: String, source: String, target: String) = "https://translate.googleapis.com/translate_a/single"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", code(source))
            .addQueryParameter("tl", code(target))
            .addQueryParameter("dt", "t")
            .addQueryParameter("q", text)
            .build()

        fun parse(body: String, original: String): String {
            val root = try {
                Json.parseToJsonElement(body).jsonArray
            } catch (e: Exception) {
                throw PageTranslationException("Google Translate sent an unreadable answer", e)
            }
            val parts = root.firstOrNull() as? JsonArray
                ?: throw PageTranslationException("Google Translate sent an unexpected answer")
            val joined = parts.mapNotNull { part ->
                ((part as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content
            }.joinToString("")
            return joined.takeIf { it.isNotBlank() }
                ?: throw PageTranslationException("Google Translate returned an empty translation")
        }
    }
}
