package eu.kanade.tachiyomi.ui.reader.translate.ai

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test

class AiProtocolsTest {

    @Test
    fun `z ai uses its documented OpenAI compatible endpoint and bearer auth`() {
        val profile = AiProfile(id = "zai", name = "Z.AI", kind = AiProviderKind.ZAI.id)
        val call = AiProtocols.buildCall(profile, "zai-secret", ChatMessage("system", "translate"), useVision = false)

        call.url shouldBe "https://api.z.ai/api/paas/v4/chat/completions"
        call.headers["Authorization"] shouldBe "Bearer zai-secret"
        val body = Json.parseToJsonElement(call.body).jsonObject
        body["model"]?.jsonPrimitive?.content shouldBe "glm-5.4"
    }

    @Test
    fun `nvidia nim uses hosted inference endpoint and bearer auth`() {
        val profile = AiProfile(id = "nim", name = "NVIDIA NIM", kind = AiProviderKind.NVIDIA_NIM.id)
        val call = AiProtocols.buildCall(profile, "nim-secret", ChatMessage("system", "translate"), useVision = false)

        call.url shouldBe "https://integrate.api.nvidia.com/v1/chat/completions"
        call.headers["Authorization"] shouldBe "Bearer nim-secret"
        val body = Json.parseToJsonElement(call.body).jsonObject
        body["model"]?.jsonPrimitive?.content shouldBe "deepseek-ai/deepseek-v4-flash"
    }

    @Test
    fun `removed provider identifiers cannot be selected as built in providers`() {
        AiProviderKind.fromId("mistral") shouldBe AiProviderKind.CUSTOM
        AiProviderKind.fromId("openrouter") shouldBe AiProviderKind.CUSTOM
    }

    @Test
    fun `both new providers parse standard OpenAI compatible replies`() {
        val reply = """{"choices":[{"message":{"content":"OK"}}],"usage":{"prompt_tokens":2,"completion_tokens":1}}"""
        AiProtocols.parseReply(AiProtocol.OPENAI, reply).text shouldBe "OK"
    }
}
