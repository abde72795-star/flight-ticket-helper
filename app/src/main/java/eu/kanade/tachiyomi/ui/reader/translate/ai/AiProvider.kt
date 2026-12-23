package eu.kanade.tachiyomi.ui.reader.translate.ai

import kotlinx.serialization.Serializable

// KMK -->
/** Wire format a provider speaks. Most providers expose the OpenAI chat completions API. */
enum class AiProtocol { OPENAI, GEMINI, CLAUDE }

enum class AiProviderKind(
    val id: String,
    val label: String,
    val protocol: AiProtocol,
    val defaultBaseUrl: String,
    val defaultModel: String,
    /** Model used when the page image is sent too; blank means the provider has no known vision model. */
    val defaultVisionModel: String,
    /** Hidden legacy providers remain readable so existing saved profiles are not broken. */
    val selectable: Boolean = true,
) {
    DEEPSEEK("deepseek", "DeepSeek", AiProtocol.OPENAI, "https://api.deepseek.com", "deepseek-flash", ""),
    OPENAI("openai", "OpenAI", AiProtocol.OPENAI, "https://api.openai.com/v1", "gpt-6-luna", "gpt-6-luna"),
    GEMINI(
        "gemini",
        "Google Gemini",
        AiProtocol.GEMINI,
        "https://generativelanguage.googleapis.com/v1beta",
        "gemini-3.8-flash",
        "gemini-3.8-flash",
    ),
    CLAUDE(
        "claude",
        "Anthropic Claude",
        AiProtocol.CLAUDE,
        "https://api.anthropic.com",
        "claude-sonnet-5-5",
        "claude-haiku-5-5",
    ),
    // Retain legacy IDs and endpoints for already-saved profiles, but do not offer them for new profiles.
    OPENROUTER(
        "openrouter",
        "OpenRouter (legacy)",
        AiProtocol.OPENAI,
        "https://openrouter.ai/api/v1",
        "openai/gpt-6-luna",
        "openai/gpt-6-luna",
        selectable = false,
    ),
    GROQ(
        "groq",
        "Groq",
        AiProtocol.OPENAI,
        "https://api.groq.com/openai/v1",
        "openai/gpt-oss-120b",
        "",
    ),
    MISTRAL(
        "mistral",
        "Mistral (legacy)",
        AiProtocol.OPENAI,
        "https://api.mistral.ai/v1",
        "mistral-small-latest",
        "mistral-small-latest",
        selectable = false,
    ),
    ZAI(
        "zai",
        "Z.AI / GLM",
        AiProtocol.OPENAI,
        "https://api.z.ai/api/paas/v4",
        "glm-5.4",
        "",
    ),
    NVIDIA_NIM(
        "nvidia-nim",
        "NVIDIA NIM",
        AiProtocol.OPENAI,
        "https://integrate.api.nvidia.com/v1",
        "nvidia/llama-3.3-nemotron-super-49b-v1.5",
        "",
    ),
    CUSTOM("custom", "Custom (OpenAI-compatible)", AiProtocol.OPENAI, "", "", ""),
    ;

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}

private val RETIRED_MODELS = mapOf(
    AiProviderKind.DEEPSEEK to setOf("deepseek-chat", "deepseek-reasoner"),
    AiProviderKind.GROQ to setOf("llama-3.3-70b-versatile", "meta-llama/llama-4-scout-17b-16e-instruct"),
    AiProviderKind.CLAUDE to setOf("claude-3-5-haiku-latest", "claude-3-5-haiku-20241022"),
    AiProviderKind.MISTRAL to setOf("pixtral-12b-2409"),
)

/**
 * One saved provider configuration. The API key is NOT part of this class: it lives in [KeyVault].
 * Prices are optional and only used to estimate the cost shown to the user.
 */
@Serializable
data class AiProfile(
    val id: String,
    val name: String,
    val kind: String = AiProviderKind.OPENAI.id,
    val baseUrl: String = "",
    val model: String = "",
    val visionModel: String = "",
    /** Extra instructions appended to the system prompt of this profile only. */
    val systemPrompt: String = "",
    val priceInPerMillion: Double? = null,
    val priceOutPerMillion: Double? = null,
) {
    val providerKind: AiProviderKind get() = AiProviderKind.fromId(kind)

    val effectiveBaseUrl: String get() = baseUrl.ifBlank { providerKind.defaultBaseUrl }.trim()

    val effectiveModel: String get() = current(model).ifBlank { providerKind.defaultModel }.trim()

    /** Blank follows the chosen model for providers that can read images, so a retired default is never used. */
    val effectiveVisionModel: String
        get() = current(visionModel).ifBlank {
            if (providerKind.defaultVisionModel.isNotBlank()) effectiveModel else ""
        }.trim()

    val supportsVision: Boolean get() = effectiveVisionModel.isNotBlank()

    /** A saved model that its provider has shut down counts as blank, so the current default is used. */
    private fun current(id: String): String = if (id.trim() in RETIRED_MODELS[providerKind].orEmpty()) "" else id
}

/** Raised with a message that can be shown to the user. */
class AiException(
    val type: Type,
    message: String,
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {

    enum class Type { CONFIG, AUTH, RATE_LIMIT, SERVER, NETWORK, BAD_REPLY, OTHER }

    /** Whether trying the fallback profile can help. */
    val fallbackHelps: Boolean get() = type != Type.CONFIG && type != Type.BAD_REPLY
}
// KMK <--
