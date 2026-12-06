package eu.kanade.tachiyomi.ui.reader.translate.ai

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// KMK -->
/** Sends one chat request to a provider, retrying rate limits and transient server errors. */
class AiClient(baseClient: OkHttpClient) {

    private val client = baseClient.newBuilder()
        .callTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun chat(profile: AiProfile, apiKey: String, message: ChatMessage, useVision: Boolean): ChatReply {
        if (apiKey.isBlank()) throw AiException(AiException.Type.CONFIG, "Enter the API key for \"${profile.name}\"")
        if (profile.effectiveBaseUrl.isBlank()) throw AiException(AiException.Type.CONFIG, "Enter the base URL")
        val model = if (useVision) profile.effectiveVisionModel else profile.effectiveModel
        if (model.isBlank()) throw AiException(AiException.Type.CONFIG, "Enter the model ID")

        val call = AiProtocols.buildCall(profile, apiKey, message, useVision)
        var attempt = 0
        while (true) {
            try {
                return execute(profile, call)
            } catch (e: AiException) {
                val retryable = e.type == AiException.Type.RATE_LIMIT || e.type == AiException.Type.SERVER
                if (!retryable || attempt >= MAX_RETRIES) throw e
                attempt++
                val wait = (e.retryAfterSeconds ?: (2L shl attempt)).coerceIn(1L, MAX_WAIT_SECONDS)
                delay(wait * 1000)
            }
        }
    }

    private suspend fun execute(profile: AiProfile, call: HttpCall): ChatReply {
        val request = Request.Builder()
            .url(call.url)
            .apply { call.headers.forEach { (k, v) -> header(k, v) } }
            .post(call.body.toRequestBody(JSON))
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IllegalArgumentException) {
            throw AiException(AiException.Type.CONFIG, "The base URL is not valid", cause = e)
        } catch (e: IOException) {
            throw AiException(AiException.Type.NETWORK, "Network error: ${e.message ?: e.javaClass.simpleName}", cause = e)
        }
        response.use {
            val text = it.body.string()
            if (!it.isSuccessful) {
                throw AiProtocols.errorFor(it.code, text, it.header("Retry-After")?.toLongOrNull())
            }
            return AiProtocols.parseReply(profile.providerKind.protocol, text)
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val MAX_RETRIES = 2
        const val MAX_WAIT_SECONDS = 20L
    }
}
// KMK <--
