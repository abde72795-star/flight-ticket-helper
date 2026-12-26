package eu.kanade.tachiyomi.ui.reader.translate.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

// KMK -->
class ChatMessage(
    val system: String,
    val user: String,
    /** JPEG bytes of the page, sent only when vision is used. */
    val imageJpeg: ByteArray? = null,
)

class HttpCall(val url: String, val headers: Map<String, String>, val body: String)

class ChatReply(val text: String, val inputTokens: Long, val outputTokens: Long)

/**
 * Pure request building / reply parsing for every supported wire format.
 * No network and no Android classes, so it is covered by plain unit tests.
 */
object AiProtocols {

    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val MAX_OUTPUT_TOKENS = 8192

    fun buildCall(profile: AiProfile, apiKey: String, message: ChatMessage, useVision: Boolean): HttpCall {
        val kind = profile.providerKind
        val model = if (useVision) profile.effectiveVisionModel else profile.effectiveModel
        val base = profile.effectiveBaseUrl.trimEnd('/')
        val image = message.imageJpeg?.takeIf { useVision }?.let { Base64.getEncoder().encodeToString(it) }
        return when (kind.protocol) {
            AiProtocol.OPENAI -> HttpCall(
                url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions",
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                body = openAiBody(model, message, image),
            )
            AiProtocol.GEMINI -> HttpCall(
                url = if (base.contains(":generateContent")) base else "$base/models/${model.removePrefix("models/")}:generateContent",
                headers = mapOf("x-goog-api-key" to apiKey),
                body = geminiBody(message, image),
            )
            AiProtocol.CLAUDE -> HttpCall(
                url = if (base.endsWith("/v1/messages")) base else "${base.removeSuffix("/v1")}/v1/messages",
                headers = mapOf("x-api-key" to apiKey, "anthropic-version" to ANTHROPIC_VERSION),
                body = claudeBody(model, message, image),
            )
        }
    }

    private fun openAiBody(model: String, message: ChatMessage, image: String?): String = buildJsonObject {
        put("model", model)
        // GPT-5 and later, and the o-series, reject a custom temperature.
        if (!Regex("(^|/)(gpt-[5-9]|o[1-9](-|$))").containsMatchIn(model)) put("temperature", 0.2)
        putJsonArray("messages") {
            add(
                buildJsonObject {
                    put("role", "system")
                    put("content", message.system)
                },
            )
            add(
                buildJsonObject {
                    put("role", "user")
                    if (image == null) {
                        put("content", message.user)
                    } else {
                        putJsonArray("content") {
                            add(
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", message.user)
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$image") }
                                },
                            )
                        }
                    }
                },
            )
        }
    }.toString()

    private fun geminiBody(message: ChatMessage, image: String?): String = buildJsonObject {
        putJsonObject("systemInstruction") {
            putJsonArray("parts") { add(buildJsonObject { put("text", message.system) }) }
        }
        putJsonArray("contents") {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", message.user) })
                        if (image != null) {
                            add(
                                buildJsonObject {
                                    putJsonObject("inline_data") {
                                        put("mime_type", "image/jpeg")
                                        put("data", image)
                                    }
                                },
                            )
                        }
                    }
                },
            )
        }
        putJsonObject("generationConfig") {
            put("temperature", 0.2)
            put("responseMimeType", "application/json")
        }
    }.toString()

    private fun claudeBody(model: String, message: ChatMessage, image: String?): String = buildJsonObject {
        put("model", model)
        put("max_tokens", MAX_OUTPUT_TOKENS)
        put("system", message.system)
        putJsonArray("messages") {
            add(
                buildJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        if (image != null) {
                            add(
                                buildJsonObject {
                                    put("type", "image")
                                    putJsonObject("source") {
                                        put("type", "base64")
                                        put("media_type", "image/jpeg")
                                        put("data", image)
                                    }
                                },
                            )
                        }
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", message.user)
                            },
                        )
                    }
                },
            )
        }
    }.toString()

    fun parseReply(protocol: AiProtocol, body: String): ChatReply {
        val root = try {
            Json.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            throw AiException(AiException.Type.BAD_REPLY, "The provider reply is not valid JSON", cause = e)
        }
        return when (protocol) {
            AiProtocol.OPENAI -> {
                val text = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject?.get("content")?.let(::contentText)
                val usage = root["usage"] as? JsonObject
                ChatReply(
                    text ?: throw noText(),
                    usage.long("prompt_tokens"),
                    usage.long("completion_tokens"),
                )
            }
            AiProtocol.GEMINI -> {
                val text = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                    ?.joinToString("")?.takeIf { it.isNotEmpty() }
                val usage = root["usageMetadata"] as? JsonObject
                ChatReply(
                    text ?: throw noText(),
                    usage.long("promptTokenCount"),
                    usage.long("candidatesTokenCount"),
                )
            }
            AiProtocol.CLAUDE -> {
                val text = root["content"]?.jsonArray
                    ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                    ?.joinToString("")?.takeIf { it.isNotEmpty() }
                val usage = root["usage"] as? JsonObject
                ChatReply(
                    text ?: throw noText(),
                    usage.long("input_tokens"),
                    usage.long("output_tokens"),
                )
            }
        }
    }

    private fun noText() = AiException(AiException.Type.BAD_REPLY, "The provider returned no text")

    /** OpenAI style `content` is a string, or a list of parts with `text`. */
    private fun contentText(element: kotlinx.serialization.json.JsonElement): String? = when (element) {
        is JsonPrimitive -> element.contentOrNull
        else -> element.jsonArray.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
            .joinToString("").takeIf { it.isNotEmpty() }
    }

    private fun JsonObject?.long(name: String): Long = this?.get(name)?.jsonPrimitive?.longOrNull ?: 0L

    /** Maps an HTTP failure to a user readable error, using the provider message when there is one. */
    fun errorFor(code: Int, body: String, retryAfter: Long?): AiException {
        val detail = runCatching {
            val error = Json.parseToJsonElement(body).jsonObject["error"]
            when (error) {
                is JsonObject -> error["message"]?.jsonPrimitive?.contentOrNull
                is JsonPrimitive -> error.contentOrNull
                else -> null
            }
        }.getOrNull()?.take(200)
        val suffix = detail?.let { ": $it" }.orEmpty()
        return when (code) {
            401, 403 -> AiException(AiException.Type.AUTH, "Invalid API key or no access (HTTP $code)$suffix")
            404 -> AiException(AiException.Type.CONFIG, "Model or address not found (HTTP 404)$suffix")
            429 -> AiException(AiException.Type.RATE_LIMIT, "Rate limit or quota exceeded (HTTP 429)$suffix", retryAfter)
            in 500..599 -> AiException(AiException.Type.SERVER, "Provider server error (HTTP $code)$suffix", retryAfter)
            else -> AiException(AiException.Type.OTHER, "Provider error (HTTP $code)$suffix")
        }
    }
}
// KMK <--
