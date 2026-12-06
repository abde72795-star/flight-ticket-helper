package eu.kanade.tachiyomi.ui.reader.translate

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Microsoft/Bing's public web translator. This is an unofficial web endpoint, not the paid Azure API.
 * The short-lived page token is fetched on demand and is never persisted or logged.
 */
class BingWebTranslator(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .build()
    private val tokenMutex = Mutex()

    @Volatile
    private var cachedToken: Token? = null

    suspend fun translate(texts: List<String>, source: String, target: String): List<String> {
        if (texts.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var length = 0
        texts.indices.forEach { index ->
            val size = texts[index].length + 32
            if (current.isNotEmpty() && length + size > MAX_QUERY_CHARS) {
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
                values.map { if (it.isBlank()) it else translateOne(it, source, target) }
            } else {
                val markers = values.indices.map { "ZXQKOMIKKU${it}QXZ" }
                val payload = values.indices.joinToString("\n") { "${values[it]}\n${markers[it]}" }
                val grouped = translateOne(payload, source, target)
                splitMarked(grouped, markers) ?: values.map { value ->
                    if (value.isBlank()) value else translateOne(value, source, target)
                }
            }
            indexes.forEachIndexed { index, original -> output[original] = translated[index] }
            if (groupIndex < groups.lastIndex) delay(RATE_LIMIT_MS)
        }
        return output.mapIndexed { index, value -> value ?: texts[index] }
    }

    private suspend fun translateOne(text: String, source: String, target: String): String {
        var token = token(force = false)
        repeat(2) { attempt ->
            val url = TRANSLATE_URL.toHttpUrl().newBuilder()
                .addQueryParameter("isVertical", "1")
                .addQueryParameter("IG", token.ig)
                .addQueryParameter("IID", token.iid)
                .build()
            val form = FormBody.Builder()
                .add("text", text)
                .add("fromLang", if (source == TranslationLanguages.AUTO) "auto-detect" else TranslationProviderLanguageCodes.microsoft(source))
                .add("to", TranslationProviderLanguageCodes.microsoft(target))
                .add("token", token.value)
                .add("key", token.key)
                .add("isAuthv2", "true")
                .add("tryFetchingGenderDebiasedTranslations", "true")
                .build()
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "application/json")
                .header("Cookie", "MUID=${token.muid}")
                .post(form)
                .build()
            val response = try {
                client.newCall(request).await()
            } catch (e: IOException) {
                throw PageTranslationException("Could not reach Microsoft Translator", e)
            }
            response.use {
                val body = it.body.string()
                val tokenRejected = it.code == 401 || isTokenRejected(body)
                if (tokenRejected && attempt == 0) {
                    token = token(force = true)
                    delay(RATE_LIMIT_MS)
                    return@repeat
                }
                if (tokenRejected || it.code == 403 || it.code == 429) {
                    throw PageTranslationException("Microsoft Translator web service is temporarily blocked or rate-limited")
                }
                if (!it.isSuccessful) {
                    throw PageTranslationException("Microsoft Translator error (HTTP ${it.code})")
                }
                return parseTranslation(body)
            }
        }
        throw PageTranslationException("Microsoft Translator rejected its session token")
    }

    private suspend fun token(force: Boolean): Token = tokenMutex.withLock {
        val current = cachedToken
        if (!force && current != null && System.currentTimeMillis() < current.expiresAt) return@withLock current
        val request = Request.Builder()
            .url(TOKEN_URL)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Accept", "text/html")
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not initialize Microsoft Translator", e)
        }
        response.use {
            val html = it.body.string()
            if (!it.isSuccessful) throw PageTranslationException("Microsoft Translator initialization failed (HTTP ${it.code})")
            val ig = quotedValue(html, "IG:\"") ?: throw tokenPageError()
            val iid = quotedValue(html, "data-iid=\"") ?: throw tokenPageError()
            val helperStart = html.indexOf("params_AbusePreventionHelper = ")
            if (helperStart < 0) throw tokenPageError()
            val arrayStart = html.indexOf('[', helperStart)
            val arrayEnd = html.indexOf(';', arrayStart)
            if (arrayStart < 0 || arrayEnd < 0) throw tokenPageError()
            val helper = runCatching { Json.parseToJsonElement(html.substring(arrayStart, arrayEnd)).jsonArray }.getOrNull()
                ?: throw tokenPageError()
            if (helper.size < 2) throw tokenPageError()
            val key = helper[0].jsonPrimitive.contentOrNull?.takeIf { value -> value.isNotBlank() } ?: throw tokenPageError()
            val value = helper[1].jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() } ?: throw tokenPageError()
            val lifetime = helper.getOrNull(2)?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.coerceIn(0L, 3_600_000L)
                ?: 3_600_000L
            val muid = it.headers.values("Set-Cookie")
                .firstNotNullOfOrNull { cookie -> cookie.takeIf { it.startsWith("MUID=", true) }?.substringAfter('=')?.substringBefore(';') }
                ?: quotedValue(html, "\"muid\":\"")
                ?: throw tokenPageError()
            Token(ig, iid, key, value, muid, System.currentTimeMillis() + lifetime).also { cachedToken = it }
        }
    }

    private fun parseTranslation(body: String): String {
        val root = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull()
            ?: throw PageTranslationException("Microsoft Translator returned an unreadable answer")
        val translations = root.firstOrNull()?.jsonObject?.get("translations")?.jsonArray
            ?: throw PageTranslationException("Microsoft Translator returned no translations")
        return translations.mapNotNull { item ->
            item.jsonObject["text"]?.jsonPrimitive?.contentOrNull
        }.joinToString("").takeIf { it.isNotBlank() }
            ?: throw PageTranslationException("Microsoft Translator returned empty text")
    }

    private fun isTokenRejected(body: String): Boolean =
        runCatching {
            Json.parseToJsonElement(body).jsonArray.firstOrNull()?.jsonObject
                ?.get("statusCode")?.jsonPrimitive?.contentOrNull == "401"
        }.getOrDefault(false)

    private fun quotedValue(text: String, marker: String): String? {
        val start = text.indexOf(marker)
        if (start < 0) return null
        val begin = start + marker.length
        val end = text.indexOf('"', begin)
        if (end < 0) return null
        return text.substring(begin, end).takeIf { it.isNotBlank() }
    }

    private fun splitMarked(reply: String, markers: List<String>): List<String>? {
        val parts = ArrayList<String>(markers.size)
        var remaining = reply
        markers.forEach { marker ->
            val index = remaining.indexOf(marker)
            if (index < 0) return null
            parts += remaining.substring(0, index).trim()
            remaining = remaining.substring(index + marker.length).trimStart()
        }
        return parts.takeIf { it.size == markers.size }
    }

    private fun tokenPageError() = PageTranslationException("Microsoft Translator changed its web page; the free endpoint could not be initialized")

    private data class Token(
        val ig: String,
        val iid: String,
        val key: String,
        val value: String,
        val muid: String,
        val expiresAt: Long,
    )

    private companion object {
        const val MAX_QUERY_CHARS = 4500
        const val RATE_LIMIT_MS = 1000L
        const val TOKEN_URL = "https://www.bing.com/translator"
        const val TRANSLATE_URL = "https://www.bing.com/ttranslatev3"
        const val BROWSER_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36"
    }
}
