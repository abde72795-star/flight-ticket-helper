package eu.kanade.tachiyomi.ui.reader.translate

import eu.kanade.tachiyomi.ui.reader.translate.ai.AiClient
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiException
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfile
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.ai.ChatMessage
import kotlinx.coroutines.CancellationException

class TranslateRequest(
    val texts: List<String>,
    val source: String,
    val target: String,
    /** JPEG of the page, only used when vision is enabled and the profile supports it. */
    val pageJpeg: ByteArray?,
)

class TranslateResult(val texts: List<String>, val usedVision: Boolean, val profileName: String)

/**
 * Translates with the default AI profile and, when that fails for a reason a second provider could fix
 * (network, quota, bad key), with the fallback profile.
 */
class TextTranslator(
    private val store: AiProfileStore,
    private val client: AiClient,
    private val preferences: TranslationPreferences,
    private val google: GoogleWebTranslator,
    private val bing: BingWebTranslator,
    private val caiyun: CaiyunWebTranslator,
) {
    private fun options(profile: AiProfile, request: TranslateRequest, vision: Boolean) = PromptOptions(
        source = request.source,
        target = request.target,
        template = StyleTemplate.fromId(preferences.styleTemplate().get()),
        customStyle = preferences.customStyle().get(),
        profileInstructions = profile.systemPrompt,
        withImage = vision,
    )

    /** Everything that changes the translated text, for the cache key. Never contains the API key. */
    private fun effectiveEngine(): String {
        val selected = preferences.engine().get()
        // A fresh install defaults to AI in older preference sets, but has no AI profile yet.
        // Use the free Google Web translator until the user configures an AI profile; do not
        // leave every page untranslated just because the optional AI profile is absent.
        return if (selected == TranslationEngine.AI.id && store.defaultProfile() == null) {
            TranslationEngine.GOOGLE_WEB.id
        } else {
            selected
        }
    }

    fun signature(): String {
        if (online()) return "${effectiveEngine()}|b${preferences.batchSize().get()}|e${preferences.epoch().get()}"
        val profile = store.defaultProfile() ?: return "none"
        // The reader sends OCR text only; page images are never attached to translation requests.
        val vision = false
        val model = profile.effectiveModel
        val dummy = TranslateRequest(emptyList(), preferences.sourceLanguage().get(), preferences.targetLanguage().get(), null)
        val prompt = LlmPrompt.system(options(profile, dummy, vision))
        return listOf(profile.id, profile.kind, profile.effectiveBaseUrl, model, vision, prompt.hashCode(), "b${preferences.batchSize().get()}").joinToString("|") +
            "|e${preferences.epoch().get()}"
    }

    private fun online() = effectiveEngine() != TranslationEngine.AI.id

    suspend fun translate(request: TranslateRequest): TranslateResult {
        if (online()) {
            val selectedEngine = preferences.engine().get()
            val engine = effectiveEngine()
            val missingAiProfile = selectedEngine == TranslationEngine.AI.id && engine == TranslationEngine.GOOGLE_WEB.id
            val name = if (missingAiProfile) "Google Web (automatic fallback: no AI profile)" else when (engine) {
                TranslationEngine.MYMEMORY.id -> "MyMemory"
                TranslationEngine.YANDEX.id -> "Yandex"
                TranslationEngine.REVERSO.id -> "Reverso"
                TranslationEngine.MICROSOFT.id -> "Microsoft Translator"
                TranslationEngine.DEEPL_WEB.id -> "DeepL web"
                TranslationEngine.CAIYUN.id -> "Caiyun Web"
                TranslationEngine.GOOGLE_WEB.id -> "Google Web"
                TranslationEngine.YANDEX_WEB.id -> "Yandex Web"
                TranslationEngine.BING_WEB.id -> "Bing Web"
                TranslationEngine.DEEPL_SITE_WEB.id -> "DeepL Web (site)"
                else -> "Google"
            }
            val (translated, usedEngine) = try {
                when (engine) {
                    TranslationEngine.MYMEMORY.id -> {
                        if (request.source == TranslationLanguages.AUTO) {
                            throw PageTranslationException("MyMemory needs a selected source language")
                        }
                        google.translateMyMemory(request.texts, request.source, request.target)
                    }
                    TranslationEngine.YANDEX.id -> google.translateYandex(request.texts, request.source, request.target)
                    TranslationEngine.REVERSO.id -> google.translateReverso(request.texts, request.source, request.target)
                    TranslationEngine.MICROSOFT.id -> bing.translate(request.texts, request.source, request.target)
                    TranslationEngine.DEEPL_WEB.id -> google.translateDeepL(request.texts, request.source, request.target)
                    TranslationEngine.CAIYUN.id -> caiyun.translate(request.texts, request.source, request.target)
                    // These four entries are independent selectors for the supplied website frontends.
                    // Google, Yandex and Bing currently expose the same public web routes already used
                    // by their legacy entries; DeepL site mode uses the website's array-text request.
                    TranslationEngine.GOOGLE_WEB.id -> google.translate(request.texts, request.source, request.target)
                    TranslationEngine.YANDEX_WEB.id -> google.translateYandex(request.texts, request.source, request.target)
                    TranslationEngine.BING_WEB.id -> bing.translate(request.texts, request.source, request.target)
                    TranslationEngine.DEEPL_SITE_WEB.id -> google.translateDeepLSiteWeb(request.texts, request.source, request.target)
                    else -> google.translate(request.texts, request.source, request.target)
                } to name
            } catch (e: CancellationException) {
                throw e
            } catch (primary: Exception) {
                if (engine == TranslationEngine.ONLINE.id || engine == TranslationEngine.GOOGLE_WEB.id) {
                    throw PageTranslationException(primary.message ?: "Google translation failed", primary)
                }
                try {
                    google.translate(request.texts, request.source, request.target) to "$name unavailable · Google fallback"
                } catch (fallback: Exception) {
                    if (fallback is CancellationException) throw fallback
                    throw PageTranslationException(
                        "$name failed: ${primary.message ?: "service unavailable"}; Google fallback failed: ${fallback.message ?: "service unavailable"}",
                        fallback,
                    )
                }
            }
            return TranslateResult(translated, false, usedEngine)
        }
        val primary = store.defaultProfile()
            ?: throw PageTranslationException("Add an AI model first (Reader settings > Your AI model)")
        try {
            return attempt(primary, request)
        } catch (e: AiException) {
            val fallback = store.fallbackProfile()
            if (fallback == null || !e.fallbackHelps) throw PageTranslationException(e.message ?: "Translation failed", e)
            try {
                return attempt(fallback, request)
            } catch (second: AiException) {
                throw PageTranslationException(
                    "${primary.name}: ${e.message}; ${fallback.name}: ${second.message}",
                    second,
                )
            }
        }
    }

    private suspend fun attempt(profile: AiProfile, request: TranslateRequest): TranslateResult {
        val key = store.apiKey(profile.id).orEmpty()
        val vision = preferences.visionEnabled().get() && profile.supportsVision && request.pageJpeg != null
        val system = LlmPrompt.system(options(profile, request, vision))
        val user = LlmPrompt.user(request.texts)

        suspend fun ask(userText: String): List<String> {
            val reply = client.chat(profile, key, ChatMessage(system, userText, request.pageJpeg), vision)
            store.record(profile.id, reply)
            return LlmPrompt.parse(reply.text, request.texts.size)
        }

        val texts = try {
            ask(user)
        } catch (e: PageTranslationException) {
            // One more try with an explicit reminder; malformed lists are the most common model slip.
            ask(user + "\n\nReturn exactly ${request.texts.size} strings as a JSON array.")
        }
        return TranslateResult(texts, vision, profile.name)
    }
}
