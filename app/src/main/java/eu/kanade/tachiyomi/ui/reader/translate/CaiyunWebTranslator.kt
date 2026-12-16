package eu.kanade.tachiyomi.ui.reader.translate

import android.util.Base64
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID

/**
 * Caiyun's public web translator endpoint used by the fanyi.caiyunapp.com web client.
 *
 * This is an unofficial integration: it uses the website's shared public web token,
 * not a private user API key. Caiyun may change or restrict this endpoint at any time.
 */
class CaiyunWebTranslator(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val jwtMutex = Mutex()
    private val requestMutex = Mutex()
    private val browserId = UUID.randomUUID().toString()

    @Volatile
    private var cachedJwt: Jwt? = null

    suspend fun translate(texts: List<String>, source: String, target: String): List<String> {
        if (texts.isEmpty()) return emptyList()
        if (!supports(source, target)) {
            throw PageTranslationException("Caiyun does not support this language pair")
        }

        val sourceCode = caiyunSourceCode(source)
        val targetCode = caiyunTargetCode(target)
        val output = ArrayList<String>(texts.size)

        // Keep each request modest; Caiyun's web endpoint accepts a list of segments.
        for (start in texts.indices step MAX_BATCH_SIZE) {
            val batch = texts.subList(start, minOf(start + MAX_BATCH_SIZE, texts.size))
            val translated = if (batch.all { it.isBlank() }) {
                batch.toList()
            } else {
                requestMutex.withLock {
                    translateBatch(batch, sourceCode, targetCode)
                }
            }
            output += translated
            if (start + MAX_BATCH_SIZE < texts.size) delay(BATCH_PAUSE_MS)
        }
        return output
    }

    private suspend fun translateBatch(texts: List<String>, source: String, target: String): List<String> {
        var jwt = jwt(force = false)
        repeat(2) { attempt ->
            val payload = buildJsonObject {
                putJsonArray("source") { texts.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                put("trans_type", "${source}2$target")
                put("request_id", "web_fanyi")
                put("media", "text")
                put("os_type", "web")
                put("dict", false)
                put("cached", true)
                put("replaced", true)
                put("browser_id", browserId)
            }.toString().toRequestBody("application/json; charset=UTF-8".toMediaType())

            val request = Request.Builder()
                .url(TRANSLATE_URL)
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", WEB_ORIGIN)
                .header("Referer", "$WEB_ORIGIN/")
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("app-name", "xy")
                .header("os-type", "web")
                .header("device-id", browserId)
                .header("X-Authorization", PUBLIC_WEB_TOKEN)
                .header("T-Authorization", jwt.value)
                .post(payload)
                .build()

            val response = try {
                client.newCall(request).await()
            } catch (e: IOException) {
                throw PageTranslationException("Could not reach Caiyun web translation", e)
            }

            response.use {
                val body = it.body.string()
                if ((it.code == 401 || isTokenRejected(body)) && attempt == 0) {
                    jwt = jwt(force = true)
                    return@repeat
                }
                if (!it.isSuccessful) {
                    throw PageTranslationException("Caiyun web error (HTTP ${it.code})")
                }
                val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                    ?: throw PageTranslationException("Caiyun returned an unreadable answer")
                val targets = root["target"]?.jsonArray
                    ?: throw PageTranslationException("Caiyun returned no translated segments")
                if (targets.size != texts.size) {
                    throw PageTranslationException("Caiyun returned an incomplete batch")
                }
                val decoded = targets.map { item ->
                    val encoded = item.jsonPrimitive.contentOrNull
                        ?: throw PageTranslationException("Caiyun returned an invalid segment")
                    decodeTarget(encoded).takeIf { it.isNotBlank() }
                        ?: throw PageTranslationException("Caiyun returned an empty translation")
                }
                if (decoded.indices.any { index -> looksUntranslated(texts[index], decoded[index], target) }) {
                    throw PageTranslationException("Caiyun returned text that appears untranslated")
                }
                return decoded
            }
        }
        throw PageTranslationException("Caiyun rejected its web session token")
    }

    private suspend fun jwt(force: Boolean): Jwt = jwtMutex.withLock {
        val current = cachedJwt
        if (!force && current != null && System.currentTimeMillis() < current.expiresAt) {
            return@withLock current
        }

        val payload = buildJsonObject { put("browser_id", browserId) }
            .toString()
            .toRequestBody("application/json; charset=UTF-8".toMediaType())
        val request = Request.Builder()
            .url(JWT_URL)
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", WEB_ORIGIN)
            .header("Referer", "$WEB_ORIGIN/")
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("app-name", "xy")
            .header("os-type", "web")
            .header("device-id", browserId)
            .header("X-Authorization", PUBLIC_WEB_TOKEN)
            .post(payload)
            .build()

        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw PageTranslationException("Could not initialize Caiyun web session", e)
        }
        response.use {
            val body = it.body.string()
            if (!it.isSuccessful) {
                throw PageTranslationException("Caiyun session initialization failed (HTTP ${it.code})")
            }
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: throw PageTranslationException("Caiyun returned an unreadable session")
            val value = root["jwt"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { token -> token.isNotBlank() }
                ?: throw PageTranslationException("Caiyun did not issue a web session token")
            Jwt(value, System.currentTimeMillis() + JWT_CACHE_MS).also { cachedJwt = it }
        }
    }

    private fun supports(source: String, target: String): Boolean {
        // The web endpoint's published UI language set; actual pairs are still validated by the service.
        val supportedTargets = setOf("ar", "tr", "zh", "zh-Hant", "en", "ja", "ko", "es", "fr", "de", "ru", "pt", "it", "vi", "id", "th")
        return source in setOf("zh", "zh-Hant") && target in supportedTargets
    }

    private fun caiyunSourceCode(language: String): String = TranslationProviderLanguageCodes.caiyun(language)

    private fun caiyunTargetCode(language: String): String = TranslationProviderLanguageCodes.caiyun(language)

    /** Caiyun encodes each target as ROT13(Base64(UTF-8 text)). */
    private fun decodeTarget(value: String): String {
        val rotated = value.map { char ->
            when (char) {
                in 'A'..'Z' -> 'A' + (char - 'A' + 13) % 26
                in 'a'..'z' -> 'a' + (char - 'a' + 13) % 26
                else -> char
            }
        }.joinToString("")
            .replace('-', '+')
            .replace('_', '/')
        val padded = rotated + "=".repeat((4 - rotated.length % 4) % 4)
        val bytes = try {
            Base64.decode(padded, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw PageTranslationException("Caiyun returned an invalid encoded translation", e)
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private fun looksUntranslated(original: String, translated: String, target: String): Boolean {
        if (target == "zh" || target == "zh-Hant" || original.isBlank()) return false
        if (original.trim() == translated.trim() && original.count(::isCjk) >= 3) return true
        val cjkCount = translated.count(::isCjk)
        val letterCount = translated.count { it.isLetter() }
        return letterCount >= 5 && cjkCount.toFloat() / letterCount.toFloat() > 0.65f
    }

    private fun isCjk(char: Char): Boolean =
        char in '\u4E00'..'\u9FFF' || char in '\u3400'..'\u4DBF' ||
            char in '\uF900'..'\uFAFF' || char in '\u3040'..'\u30FF' ||
            char in '\uAC00'..'\uD7AF'

    private fun isTokenRejected(body: String): Boolean =
        body.contains("token", ignoreCase = true) &&
            (
                body.contains("invalid", ignoreCase = true) ||
                    body.contains("expired", ignoreCase = true) ||
                    body.contains("unauthorized", ignoreCase = true)
                )

    private data class Jwt(val value: String, val expiresAt: Long)

    private companion object {
        const val WEB_ORIGIN = "https://fanyi.caiyunapp.com"
        const val JWT_URL = "https://api.interpreter.caiyunai.com/v1/user/jwt/generate"
        const val TRANSLATE_URL = "https://api.interpreter.caiyunai.com/v1/translator"
        // Public web-client token observed in publicly distributed Caiyun web integrations.
        // It is not a private account credential and may be rotated by Caiyun.
        const val PUBLIC_WEB_TOKEN = "token:qgemv4jr1y38jyq6vhvi"
        const val MAX_BATCH_SIZE = 24
        const val BATCH_PAUSE_MS = 250L
        const val JWT_CACHE_MS = 30 * 60 * 1000L
        const val BROWSER_USER_AGENT = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
