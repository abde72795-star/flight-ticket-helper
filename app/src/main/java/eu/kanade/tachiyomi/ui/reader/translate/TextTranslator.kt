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
    val qualityRetry: Boolean = false,
    // KMK -->
    /** Earlier lines of the same chapter, for understanding only; never translated or returned. Online engines ignore it. */
    val context: List<ContextLine> = emptyList(),
    /** The lines just before [texts], for web translators that read one request as one passage. */
    val leadIn: List<String> = emptyList(),
    // KMK <--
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
        qualityRetry = request.qualityRetry,
        // KMK -->
        withContext = request.context.isNotEmpty(),
        // KMK <--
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
        if (online()) return "${effectiveEngine()}|e${preferences.epoch().get()}"
        val profile = store.defaultProfile() ?: return "none"
        // The reader sends OCR text only; page images are never attached to translation requests.
        val vision = false
        val model = profile.effectiveModel
        val dummy = TranslateRequest(emptyList(), preferences.sourceLanguage().get(), preferences.targetLanguage().get(), null)
        val prompt = LlmPrompt.system(options(profile, dummy, vision))
        val identity = listOf(profile.id, profile.kind, profile.effectiveBaseUrl, model, vision, prompt.hashCode())
        return identity.joinToString("|") +
            "|e${preferences.epoch().get()}"
    }

    private fun online() = effectiveEngine() != TranslationEngine.AI.id

    suspend fun translate(request: TranslateRequest): TranslateResult {
        if (online()) {
            val selectedEngine = preferences.engine().get()
            val engine = effectiveEngine()
            val missingAiProfile = selectedEngine == TranslationEngine.AI.id && engine == TranslationEngine.GOOGLE_WEB.id
            val name = if (missingAiProfile) {
                "Google Web (automatic fallback: no AI profile)"
            } else {
                when (engine) {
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
            }
            // KMK -->
            val lead = if (engine in READS_ONE_PASSAGE) request.leadIn else emptyList()
            val sent = lead + request.texts
            // KMK <--
            val (translated, usedEngine) = try {
                when (engine) {
                    TranslationEngine.MYMEMORY.id -> {
                        if (request.source == TranslationLanguages.AUTO) {
                            throw PageTranslationException("MyMemory needs a selected source language")
                        }
                        google.translateMyMemory(sent, request.source, request.target)
                    }
                    TranslationEngine.YANDEX.id -> google.translateYandex(sent, request.source, request.target)
                    TranslationEngine.REVERSO.id -> google.translateReverso(sent, request.source, request.target)
                    TranslationEngine.MICROSOFT.id -> bing.translate(sent, request.source, request.target)
                    TranslationEngine.DEEPL_WEB.id -> google.translateDeepL(sent, request.source, request.target)
                    TranslationEngine.CAIYUN.id -> caiyun.translate(sent, request.source, request.target)
                    // These four entries are independent selectors for the supplied website frontends.
                    // Google, Yandex and Bing currently expose the same public web routes already used
                    // by their legacy entries; DeepL site mode uses the website's array-text request.
                    TranslationEngine.GOOGLE_WEB.id -> google.translate(sent, request.source, request.target)
                    TranslationEngine.YANDEX_WEB.id -> google.translateYandex(sent, request.source, request.target)
                    TranslationEngine.BING_WEB.id -> bing.translate(sent, request.source, request.target)
                    TranslationEngine.DEEPL_SITE_WEB.id -> google.translateDeepLSiteWeb(sent, request.source, request.target)
                    else -> google.translate(sent, request.source, request.target)
                } to name
            } catch (e: CancellationException) {
                throw e
            } catch (primary: Exception) {
                if (engine == TranslationEngine.ONLINE.id || engine == TranslationEngine.GOOGLE_WEB.id) {
                    throw PageTranslationException(primary.message ?: "Google translation failed", primary)
                }
                try {
                    google.translate(sent, request.source, request.target) to "$name unavailable · Google fallback"
                } catch (fallback: Exception) {
                    if (fallback is CancellationException) throw fallback
                    throw PageTranslationException(
                        "$name failed: ${primary.message ?: "service unavailable"}; Google fallback failed: ${fallback.message ?: "service unavailable"}",
                        fallback,
                    )
                }
            }
            return TranslateResult(translated.drop(lead.size), false, usedEngine) // KMK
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

    /**
     * One bounded quality retry for segments that were returned untranslated or outside the target script.
     * Online mode deliberately switches provider family; AI mode asks the configured model again with a
     * stronger target-script constraint and may use the configured fallback profile.
     */
    suspend fun retryLowQuality(request: TranslateRequest): TranslateResult {
        if (online()) {
            val selected = effectiveEngine()
            val preferBing = selected !in setOf(TranslationEngine.BING_WEB.id, TranslationEngine.MICROSOFT.id)
            val first = if (preferBing) "Bing Web" else "Google Web"
            val (texts, provider) = try {
                if (preferBing) {
                    bing.translate(request.texts, request.source, request.target) to first
                } else {
                    google.translate(request.texts, request.source, request.target) to first
                }
            } catch (primary: Exception) {
                if (primary is CancellationException) throw primary
                try {
                    if (preferBing) {
                        google.translate(request.texts, request.source, request.target) to "Google Web (quality fallback)"
                    } else {
                        bing.translate(request.texts, request.source, request.target) to "Bing Web (quality fallback)"
                    }
                } catch (fallback: Exception) {
                    if (fallback is CancellationException) throw fallback
                    throw PageTranslationException("Quality retry failed: ${fallback.message ?: primary.message}", fallback)
                }
            }
            return TranslateResult(texts, false, provider)
        }

        val retry = TranslateRequest(
            texts = request.texts,
            source = request.source,
            target = request.target,
            pageJpeg = null,
            qualityRetry = true,
        )
        val primary = store.defaultProfile()
            ?: throw PageTranslationException("Add an AI model first (Reader settings > Your AI model)")
        try {
            return attempt(primary, retry)
        } catch (error: AiException) {
            val fallback = store.fallbackProfile()
            if (fallback == null || !error.fallbackHelps) throw PageTranslationException(error.message ?: "Quality retry failed", error)
            return try {
                attempt(fallback, retry)
            } catch (second: AiException) {
                throw PageTranslationException("${primary.name}: ${error.message}; ${fallback.name}: ${second.message}", second)
            }
        }
    }

    private suspend fun attempt(profile: AiProfile, request: TranslateRequest): TranslateResult {
        val key = store.apiKey(profile.id).orEmpty()
        val vision = preferences.visionEnabled().get() && profile.supportsVision && request.pageJpeg != null
        val system = LlmPrompt.system(options(profile, request, vision))
        // KMK -->
        val user = LlmPrompt.user(request.texts, request.context.map { it.source to it.translation })
        // KMK <--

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

    // KMK -->
    private companion object {
        /** Web engines that get the page's texts together, so lines sent ahead of them change how they read. */
        val READS_ONE_PASSAGE = listOf(
            TranslationEngine.ONLINE,
            TranslationEngine.GOOGLE_WEB,
            TranslationEngine.YANDEX,
            TranslationEngine.YANDEX_WEB,
            TranslationEngine.REVERSO,
            TranslationEngine.DEEPL_WEB,
            TranslationEngine.DEEPL_SITE_WEB,
            TranslationEngine.CAIYUN,
        ).map { it.id }
    }
    // KMK <--
}
