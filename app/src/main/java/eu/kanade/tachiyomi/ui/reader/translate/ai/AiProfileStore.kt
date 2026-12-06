package eu.kanade.tachiyomi.ui.reader.translate.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import java.util.UUID

// KMK -->
@Serializable
data class UsageTotals(val requests: Long = 0, val inputTokens: Long = 0, val outputTokens: Long = 0) {
    operator fun plus(reply: ChatReply) =
        UsageTotals(requests + 1, inputTokens + reply.inputTokens, outputTokens + reply.outputTokens)
}

/** Saved provider profiles, which one is default / fallback, and the running usage counters. */
class AiProfileStore(
    preferenceStore: PreferenceStore,
    private val vault: KeyVault,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val profilesPref = preferenceStore.getString("pref_ai_profiles", "[]")
    private val defaultPref = preferenceStore.getString("pref_ai_default_profile", "")
    private val fallbackPref = preferenceStore.getString("pref_ai_fallback_profile", "")
    private val usagePref = preferenceStore.getString(
        tachiyomi.core.common.preference.Preference.appStateKey("ai_usage"),
        "{}",
    )

    fun profiles(): List<AiProfile> = decode(profilesPref.get())

    fun profilesFlow(): Flow<List<AiProfile>> = profilesPref.changes().map(::decode)

    fun defaultIdFlow(): Flow<String> = defaultPref.changes()

    fun fallbackIdFlow(): Flow<String> = fallbackPref.changes()

    fun defaultProfile(): AiProfile? = profiles().let { all -> all.firstOrNull { it.id == defaultPref.get() } ?: all.firstOrNull() }

    fun fallbackProfile(): AiProfile? {
        val id = fallbackPref.get()
        val default = defaultProfile()
        return profiles().firstOrNull { it.id == id && it.id != default?.id }
    }

    fun newId(): String = UUID.randomUUID().toString()

    /** Creates or replaces a profile. A blank [apiKey] keeps the stored key. */
    fun save(profile: AiProfile, apiKey: String? = null) {
        val all = profiles().toMutableList()
        val index = all.indexOfFirst { it.id == profile.id }
        if (index >= 0) all[index] = profile else all += profile
        profilesPref.set(json.encodeToString(all))
        if (!apiKey.isNullOrBlank()) vault.set(profile.id, apiKey)
        if (defaultPref.get().isBlank()) defaultPref.set(profile.id)
    }

    fun delete(id: String) {
        profilesPref.set(json.encodeToString(profiles().filterNot { it.id == id }))
        vault.remove(id)
        if (defaultPref.get() == id) defaultPref.set("")
        if (fallbackPref.get() == id) fallbackPref.set("")
        val usage = usage().toMutableMap().apply { remove(id) }
        usagePref.set(json.encodeToString(usage))
    }

    fun setDefault(id: String) = defaultPref.set(id)

    fun setFallback(id: String) = fallbackPref.set(id)

    fun apiKey(id: String): String? = vault.get(id)

    fun hasKey(id: String): Boolean = !vault.get(id).isNullOrBlank()

    fun maskedKey(id: String): String = maskKey(vault.get(id))

    /** Caiyun's personal API token is encrypted by the same Android Keystore vault. */
    fun caiyunToken(): String? = vault.get(CAIYUN_TOKEN_ID)

    fun hasCaiyunToken(): Boolean = !caiyunToken().isNullOrBlank()

    fun saveCaiyunToken(token: String) = vault.set(CAIYUN_TOKEN_ID, token)

    fun clearCaiyunToken() = vault.remove(CAIYUN_TOKEN_ID)

    /** PaddleOCR official hosted API token; encrypted by Android Keystore, never stored in preferences. */
    fun paddleOcrCloudToken(): String? = vault.get(PADDLE_OCR_CLOUD_TOKEN_ID)
    fun hasPaddleOcrCloudToken(): Boolean = !paddleOcrCloudToken().isNullOrBlank()
    fun savePaddleOcrCloudToken(token: String) = vault.set(PADDLE_OCR_CLOUD_TOKEN_ID, token)
    fun clearPaddleOcrCloudToken() = vault.remove(PADDLE_OCR_CLOUD_TOKEN_ID)

    /** GLM-OCR Z.AI MaaS API key; stored separately from the existing Paddle token. */
    fun glmOcrCloudToken(): String? = vault.get(GLM_OCR_CLOUD_TOKEN_ID)
    fun hasGlmOcrCloudToken(): Boolean = !glmOcrCloudToken().isNullOrBlank()
    fun saveGlmOcrCloudToken(token: String) = vault.set(GLM_OCR_CLOUD_TOKEN_ID, token)
    fun clearGlmOcrCloudToken() = vault.remove(GLM_OCR_CLOUD_TOKEN_ID)

    fun usage(): Map<String, UsageTotals> = runCatching {
        json.decodeFromString<Map<String, UsageTotals>>(usagePref.get())
    }.getOrDefault(emptyMap())

    fun usageFlow(): Flow<Map<String, UsageTotals>> = usagePref.changes().map {
        runCatching { json.decodeFromString<Map<String, UsageTotals>>(it) }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun record(profileId: String, reply: ChatReply) {
        val current = usage()
        val updated = current + (profileId to ((current[profileId] ?: UsageTotals()) + reply))
        usagePref.set(json.encodeToString(updated))
    }

    fun resetUsage() = usagePref.set("{}")

    private fun decode(raw: String): List<AiProfile> =
        runCatching { json.decodeFromString<List<AiProfile>>(raw) }.getOrDefault(emptyList())

    companion object {
        private const val CAIYUN_TOKEN_ID = "caiyun_translation_api"
        private const val PADDLE_OCR_CLOUD_TOKEN_ID = "paddle_ocr_cloud_access_token"
        private const val GLM_OCR_CLOUD_TOKEN_ID = "glm_ocr_cloud_api_key"
        /** Cost in the user's currency, or null when the profile has no prices. */
        fun estimateCost(profile: AiProfile, usage: UsageTotals): Double? {
            val priceIn = profile.priceInPerMillion
            val priceOut = profile.priceOutPerMillion
            if (priceIn == null && priceOut == null) return null
            return (usage.inputTokens * (priceIn ?: 0.0) + usage.outputTokens * (priceOut ?: 0.0)) / 1_000_000.0
        }
    }
}
// KMK <--
