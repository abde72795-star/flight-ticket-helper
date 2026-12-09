package eu.kanade.tachiyomi.ui.reader.translate

import eu.kanade.tachiyomi.ui.reader.translate.ai.AiClient
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiException
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfile
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProtocols
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProviderKind
import eu.kanade.tachiyomi.ui.reader.translate.ai.ChatMessage
import eu.kanade.tachiyomi.ui.reader.translate.ai.UsageTotals
import eu.kanade.tachiyomi.ui.reader.translate.font.FontFormats
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import org.junit.jupiter.api.io.TempDir
import java.io.File

@ExtendWith(RobolectricExtension::class)
// KMK -->
@Config(sdk = [34], application = android.app.Application::class)
// KMK <--
class PageTranslationLogicTest {

    @Test
    fun `script detector separates Japanese Korean Chinese Latin and Arabic`() {
        ScriptDetector.detect("こんにちは、世界") shouldBe Script.JAPANESE
        ScriptDetector.detect("안녕하세요") shouldBe Script.KOREAN
        ScriptDetector.detect("你好世界") shouldBe Script.CHINESE
        ScriptDetector.detect("Hello world") shouldBe Script.LATIN
        ScriptDetector.detect("مرحبا بالعالم") shouldBe Script.ARABIC
        ScriptDetector.isRightToLeft("مرحبا بالعالم") shouldBe true
        ScriptDetector.isRightToLeft("Hello world") shouldBe false
        ScriptDetector.detect("123 !!") shouldBe Script.OTHER
    }

    @Test
    fun `llm reply parser accepts fences and prose around the array`() {
        val reply = "Here you go:\n```json\n[\"a\", \"b\"]\n```"
        LlmPrompt.parse(reply, 2) shouldBe listOf("a", "b")
    }

    @Test
    fun `llm reply parser rejects wrong item count and non json`() {
        shouldThrow<PageTranslationException> { LlmPrompt.parse("[\"a\"]", 2) }
        shouldThrow<PageTranslationException> { LlmPrompt.parse("no list here", 1) }
    }

    @Test
    fun `llm user message is an indexed json array that preserves quotes and newlines`() {
        val texts = listOf("He said \"hi\"", "line1\nline2")
        val parsed = Json.parseToJsonElement(LlmPrompt.user(texts)).jsonArray.map {
            it.jsonObject["t"]!!.jsonPrimitive.content
        }
        parsed shouldBe texts
    }

    @Test
    fun `llm indexed reply parser restores reading order and rejects duplicate indexes`() {
        LlmPrompt.parse("""[{"i":1,"t":"second"},{"i":0,"t":"first"}]""", 2) shouldBe listOf("first", "second")
        shouldThrow<PageTranslationException> {
            LlmPrompt.parse("""[{"i":0,"t":"first"},{"i":0,"t":"duplicate"}]""", 2)
        }
    }

    @Test
    fun `cache key changes with every input that affects the output`() {
        val style = RenderStyle()
        fun key(
            hash: String = "h",
            ocr: String = "o1",
            source: String = "ja",
            target: String = "en",
            provider: String = "p",
            render: Int = 1,
            style: RenderStyle = RenderStyle(),
        ) = TranslatedPageCache.key(hash, ocr, source, target, provider, render, style)

        val base = key()
        key() shouldBe base
        listOf(
            key(hash = "h2"),
            key(ocr = "o2"),
            key(source = "ko"),
            key(target = "ar"),
            key(provider = "p2"),
            key(render = 2),
            key(style = RenderStyle(fontScale = 1.25f)),
            key(style = RenderStyle(textColor = TextColorMode.WHITE)),
        ).forEach { it shouldNotBe base }
        style shouldBe RenderStyle()
    }

    @Test
    fun `cache stores reads and evicts least recently used files`(@TempDir dir: File) {
        val cache = TranslatedPageCache(File(dir, "c"), maxBytes = { 250L })
        cache.put("a", ByteArray(100) { 1 })
        File(dir, "c/a").setLastModified(1_000)
        cache.put("b", ByteArray(100) { 2 })
        File(dir, "c/b").setLastModified(2_000)
        cache.get("a") shouldNotBe null
        cache.put("c", ByteArray(100) { 3 })
        // 300 bytes > 250: the oldest file is removed, the freshly read one survives.
        cache.get("b") shouldBe null
        cache.get("a") shouldNotBe null
        cache.get("c") shouldNotBe null
        cache.clear()
        cache.sizeBytes() shouldBe 0L
    }

    private fun profile(kind: AiProviderKind) = AiProfile(id = "p", name = "test", kind = kind.id)

    @Test
    fun `openai compatible call sends bearer key and parses text and usage`() = runBlocking {
        var seen: Request? = null
        val client = AiClient(
            fakeClient {
                seen = it
                """{"choices":[{"message":{"content":"[\"hola\"]"}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
            },
        )
        val reply = client.chat(profile(AiProviderKind.OPENAI), "sk-test", ChatMessage("sys", "user"), false)
        reply.text shouldBe "[\"hola\"]"
        reply.inputTokens shouldBe 10L
        reply.outputTokens shouldBe 5L
        seen!!.header("Authorization") shouldBe "Bearer sk-test"
        seen!!.url.toString() shouldBe "https://api.openai.com/v1/chat/completions"
    }

    @Test
    fun `gemini call uses header key and reads candidate text`() = runBlocking {
        var seen: Request? = null
        val client = AiClient(
            fakeClient {
                seen = it
                """{"candidates":[{"content":{"parts":[{"text":"hi"}]}}],"usageMetadata":{"promptTokenCount":3,"candidatesTokenCount":2}}"""
            },
        )
        val reply = client.chat(profile(AiProviderKind.GEMINI), "g-key", ChatMessage("sys", "user"), false)
        reply.text shouldBe "hi"
        reply.inputTokens shouldBe 3L
        seen!!.header("x-goog-api-key") shouldBe "g-key"
        seen!!.url.toString().contains("generateContent") shouldBe true
    }

    @Test
    fun `gemini accepts a pasted full endpoint and follows the model for vision`() {
        val full = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"
        val pasted = AiProfile(id = "g", name = "g", kind = AiProviderKind.GEMINI.id, baseUrl = full, model = "gemini-3.8-flash")
        AiProtocols.buildCall(pasted, "k", ChatMessage("s", "u"), false).url shouldBe full
        val plain = AiProfile(id = "g", name = "g", kind = AiProviderKind.GEMINI.id, model = "my-model")
        plain.effectiveVisionModel shouldBe "my-model"
        AiProtocols.buildCall(plain, "k", ChatMessage("s", "u"), false).url shouldBe
            "https://generativelanguage.googleapis.com/v1beta/models/my-model:generateContent"
        AiProfile(id = "d", name = "d", kind = AiProviderKind.DEEPSEEK.id).supportsVision shouldBe false
    }

    @Test
    fun `google web reply is joined and the request carries languages and text`() {
        val body = """[[["مرحبا ","Hello ",null,null,10],["بالعالم","world",null,null,10]],null,"en"]"""
        GoogleWebTranslator.parse(body, "Hello world") shouldBe "مرحبا بالعالم"
        shouldThrow<PageTranslationException> { GoogleWebTranslator.parse("[[]]", "keep me") }
        val url = GoogleWebTranslator.buildUrl("Hi there", TranslationLanguages.AUTO, "zh")
        url.queryParameter("sl") shouldBe "auto"
        url.queryParameter("tl") shouldBe "zh-CN"
        url.queryParameter("q") shouldBe "Hi there"
        shouldThrow<PageTranslationException> { GoogleWebTranslator.parse("not json", "x") }
    }

    @Test
    fun `google sends a group in one request and restores each OCR segment`() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requests++
                    val payload = chain.request().url.queryParameter("q")!!
                    val encoded = JsonPrimitive(payload).toString()
                    respond(chain.request(), 200, "[[[$encoded,$encoded]],null,\"en\"]")
                },
            )
            .build()

        GoogleWebTranslator(client).translate(listOf("first line", "second line"), "ja", "en") shouldBe
            listOf("first line", "second line")
        requests shouldBe 1
    }

    @Test
    fun `mymemory sends a short group in one request and restores each OCR segment`() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requests++
                    val payload = chain.request().url.queryParameter("q")!!
                    val encoded = JsonPrimitive(payload).toString()
                    respond(chain.request(), 200, """{"responseStatus":200,"responseData":{"translatedText":$encoded}}""")
                },
            )
            .build()

        GoogleWebTranslator(client).translateMyMemory(listOf("first line", "second line"), "ja", "en") shouldBe
            listOf("first line", "second line")
        requests shouldBe 1
    }

    @Test
    fun `Yandex web groups OCR segments into one request and restores order`() = runBlocking {
        var requests = 0
        var sentBody = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requests++
                    sentBody = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                    val encoded = JsonPrimitive("first line\nZXQKOMIKKU0QXZ\nsecond line\nZXQKOMIKKU1QXZ").toString()
                    respond(chain.request(), 200, """[{"text":$encoded,"from":"ja","to":"en"}]""")
                },
            )
            .build()

        GoogleWebTranslator(client).translateYandex(listOf("first line", "second line"), "ja", "en") shouldBe
            listOf("first line", "second line")
        requests shouldBe 1
        sentBody.contains("brandID=int") shouldBe true
        sentBody.contains("statLang=en") shouldBe true
    }

    @Test
    fun `Reverso web groups OCR segments and sends the explicit language direction`() = runBlocking {
        var requests = 0
        var sentBody = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requests++
                    sentBody = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                    val payload = "first line\nZXQKOMIKKU0QXZ\nsecond line\nZXQKOMIKKU1QXZ"
                    val encoded = JsonPrimitive(payload).toString()
                    respond(chain.request(), 200, """{"success":true,"error":false,"translation":$encoded}""")
                },
            )
            .build()

        GoogleWebTranslator(client).translateReverso(listOf("first line", "second line"), "en", "fr") shouldBe
            listOf("first line", "second line")
        requests shouldBe 1
        sentBody.contains("\"direction\":\"ja-en\"") shouldBe true
    }

    @Test
    fun `Microsoft Bing web obtains a short-lived token and translates a grouped request`() = runBlocking {
        var getCount = 0
        var postCount = 0
        var postedCookie = ""
        var postedBody = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    if (request.method == "GET") {
                        getCount++
                        respond(
                            request,
                            200,
                            """<script>var IG:"ig-test"; params_AbusePreventionHelper = [1234567890123,"token-test",3600000];</script><div data-iid="translator.5028"></div>""",
                        ).newBuilder().header("Set-Cookie", "MUID=muid-test; Path=/;").build()
                    } else {
                        postCount++
                        postedCookie = request.header("Cookie").orEmpty()
                        postedBody = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                        val payload = "first line\nZXQKOMIKKU0QXZ\nsecond line\nZXQKOMIKKU1QXZ"
                        val encoded = JsonPrimitive(payload).toString()
                        respond(request, 200, """[{"translations":[{"text":$encoded}],"detectedLanguage":{"language":"ja"}}]""")
                    }
                },
            )
            .build()

        BingWebTranslator(client).translate(listOf("first line", "second line"), "ja", "en") shouldBe
            listOf("first line", "second line")
        getCount shouldBe 1
        postCount shouldBe 1
        postedCookie shouldBe "MUID=muid-test"
        postedBody.contains("fromLang=ja") shouldBe true
        postedBody.contains("to=en") shouldBe true
        postedBody.contains("token=token-test") shouldBe true
    }

    @Test
    fun `Microsoft Bing refreshes its page token and maps grouped OCR text`() = runBlocking {
        var pageRequests = 0
        var translationRequests = 0
        var cookie = ""
        var form = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    if (request.method == "GET") {
                        pageRequests++
                        respond(
                            request,
                            200,
                            """<script>IG:"ig-test"; params_AbusePreventionHelper = [1234567890123,"token-test",3600000];</script><div data-iid="translator.5028"></div>""",
                        ).newBuilder().header("Set-Cookie", "MUID=muid-test; Path=/;").build()
                    } else {
                        translationRequests++
                        cookie = request.header("Cookie").orEmpty()
                        form = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                        val payload = "first line\nZXQKOMIKKU0QXZ\nsecond line\nZXQKOMIKKU1QXZ"
                        val encoded = JsonPrimitive(payload).toString()
                        respond(request, 200, """[{"translations":[{"text":$encoded}],"detectedLanguage":{"language":"ja"}}]""")
                    }
                },
            )
            .build()

        BingWebTranslator(client).translate(listOf("first line", "second line"), "ja", "en") shouldBe
            listOf("first line", "second line")
        pageRequests shouldBe 1
        translationRequests shouldBe 1
        cookie shouldBe "MUID=muid-test"
        form.contains("fromLang=ja") shouldBe true
        form.contains("to=en") shouldBe true
        form.contains("token=token-test") shouldBe true
    }

    @Test
    fun `DeepL web sends adjacent OCR blocks together and restores their order`() = runBlocking {
        var requests = 0
        var body = ""
        var authorization = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    requests++
                    authorization = chain.request().header("Authorization").orEmpty()
                    body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                    val texts = Json.parseToJsonElement(body).jsonObject["text"]!!.jsonArray
                    texts.size shouldBe 1
                    val payload = texts.single().jsonPrimitive.content
                    val encoded = JsonPrimitive(payload).toString()
                    respond(chain.request(), 200, """{"translations":[{"text":$encoded}]}""")
                },
            )
            .build()

        GoogleWebTranslator(client).translateDeepL(listOf("first line", "second line"), "ja", "ar") shouldBe
            listOf("first line", "second line")
        requests shouldBe 1
        authorization shouldBe "None"
        body.contains("\"target_lang\":\"ar\"") shouldBe true
        body.contains("\"source_lang\":\"ja\"") shouldBe true
    }

    @Test
    fun `Claude profile defaults to the current Sonnet model`() {
        AiProviderKind.CLAUDE.defaultModel shouldBe "claude-sonnet-5-5"
        AiProviderKind.CLAUDE.protocol shouldBe eu.kanade.tachiyomi.ui.reader.translate.ai.AiProtocol.CLAUDE
    }

    @Test
    fun `claude call uses x-api-key and version header`() = runBlocking {
        var seen: Request? = null
        val client = AiClient(
            fakeClient {
                seen = it
                """{"content":[{"type":"text","text":"ok"}],"usage":{"input_tokens":4,"output_tokens":1}}"""
            },
        )
        val reply = client.chat(profile(AiProviderKind.CLAUDE), "c-key", ChatMessage("sys", "user"), false)
        reply.text shouldBe "ok"
        reply.outputTokens shouldBe 1L
        seen!!.header("x-api-key") shouldBe "c-key"
        seen!!.header("anthropic-version") shouldBe "2023-06-01"
    }

    @Test
    fun `vision call embeds the page image only when vision is on`() {
        val message = ChatMessage("sys", "user", byteArrayOf(1, 2, 3))
        val with = AiProtocols.buildCall(profile(AiProviderKind.OPENAI), "k", message, true)
        val without = AiProtocols.buildCall(profile(AiProviderKind.OPENAI), "k", message, false)
        with.body.contains("data:image/jpeg;base64,") shouldBe true
        without.body.contains("base64") shouldBe false
        AiProtocols.buildCall(profile(AiProviderKind.GEMINI), "k", message, true).body.contains("inline_data") shouldBe true
        AiProtocols.buildCall(profile(AiProviderKind.CLAUDE), "k", message, true).body.contains("\"base64\"") shouldBe true
    }

    @Test
    fun `wrong key is reported as an auth error and a missing key as a config error`() = runBlocking {
        val rejecting = AiClient(
            OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain -> respond(chain.request(), 401, """{"error":{"message":"bad key"}}""") })
                .build(),
        )
        val auth = shouldThrow<AiException> {
            rejecting.chat(profile(AiProviderKind.OPENAI), "wrong", ChatMessage("s", "u"), false)
        }
        auth.type shouldBe AiException.Type.AUTH
        val config = shouldThrow<AiException> {
            rejecting.chat(profile(AiProviderKind.OPENAI), "", ChatMessage("s", "u"), false)
        }
        config.type shouldBe AiException.Type.CONFIG
        Unit
    }

    @Test
    fun `custom profile uses its own base url and model`() {
        val custom = AiProfile(id = "c", name = "mine", kind = AiProviderKind.CUSTOM.id, baseUrl = "http://localhost:1234/v1/", model = "my-model")
        val call = AiProtocols.buildCall(custom, "k", ChatMessage("s", "u"), false)
        call.url shouldBe "http://localhost:1234/v1/chat/completions"
        call.body.contains("my-model") shouldBe true
    }

    @Test
    fun `cost is estimated only when prices are known`() {
        val usage = UsageTotals(requests = 2, inputTokens = 1_000_000, outputTokens = 500_000)
        AiProfileStore.estimateCost(profile(AiProviderKind.OPENAI), usage) shouldBe null
        val priced = profile(AiProviderKind.OPENAI).copy(priceInPerMillion = 1.0, priceOutPerMillion = 2.0)
        AiProfileStore.estimateCost(priced, usage) shouldBe 2.0
    }

    @Test
    fun `system prompt carries style custom instructions and skipped categories`() {
        val options = PromptOptions(
            source = "ja",
            target = "ar",
            template = StyleTemplate.CUSTOM,
            customStyle = "Use formal Arabic only",
            profileInstructions = "Keep honorifics",
            withImage = true,
        )
        val prompt = LlmPrompt.system(options)
        prompt.contains("Arabic") shouldBe true
        prompt.contains("natural target-language word order") shouldBe true
        prompt.contains("Use formal Arabic only") shouldBe true
        prompt.contains("Keep honorifics") shouldBe true
    }

    @Test
    fun `font format detection recognises each container and rejects junk`() {
        FontFormats.detect(byteArrayOf(0, 1, 0, 0)) shouldBe FontFormats.Format.TTF
        FontFormats.detect("OTTO".toByteArray()) shouldBe FontFormats.Format.OTF
        FontFormats.detect("ttcf".toByteArray()) shouldBe FontFormats.Format.TTC
        FontFormats.detect("wOFF".toByteArray()) shouldBe FontFormats.Format.WOFF
        FontFormats.detect("wOF2".toByteArray()) shouldBe FontFormats.Format.WOFF2
        FontFormats.detect("%PDF".toByteArray()) shouldBe FontFormats.Format.UNKNOWN
        FontFormats.detect(byteArrayOf(1)) shouldBe FontFormats.Format.UNKNOWN
    }

    @Test
    fun `truncated woff is rejected instead of crashing`() {
        shouldThrow<FontFormats.InvalidFontException> { FontFormats.woffToSfnt("wOFF".toByteArray()) }
    }

    @Test
    fun `vertical OCR sentence stays one translated block with original geometry`() {
        val sourceBox = android.graphics.Rect(40, 10, 64, 210)
        val source = listOf(
            TextBlock(sourceBox, "右列左列", id = "vertical-1", readingOrder = 0, verticalSource = true),
        )
        val translated = PageTranslationMapping.associate(source, listOf("ترجمة الجملة كاملة"))

        translated.size shouldBe 1
        translated.single().original shouldBe "右列左列"
        translated.single().translated shouldBe "ترجمة الجملة كاملة"
        translated.single().box shouldBe sourceBox
        translated.single().verticalSource shouldBe true
        translated.single().readingOrder shouldBe 0
    }

    @Test
    fun `translation association rejects split or missing provider results`() {
        val source = listOf(TextBlock(android.graphics.Rect(0, 0, 20, 100), "縦書き", verticalSource = true))
        shouldThrow<IllegalArgumentException> {
            PageTranslationMapping.associate(source, listOf("first", "second"))
        }
    }

    private fun fakeClient(reply: (Request) -> String): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> respond(chain.request(), 200, reply(chain.request())) })
        .build()

    private fun respond(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()
}
