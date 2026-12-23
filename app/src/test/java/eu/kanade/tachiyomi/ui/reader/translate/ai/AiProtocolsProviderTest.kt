package eu.kanade.tachiyomi.ui.reader.translate.ai

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AiProtocolsProviderTest {

    @Test
    fun `ZAI uses its documented OpenAI compatible endpoint and GLM model`() {
        val profile = AiProfile(id = "zai", name = "Z.AI", kind = AiProviderKind.ZAI.id)
        val call = AiProtocols.buildCall(
            profile = profile,
            apiKey = "zai-test-key",
            message = ChatMessage(system = "Translate accurately.", user = "Hello"),
            useVision = false,
        )

        call.url shouldBe "https://api.z.ai/api/paas/v4/chat/completions"
        call.headers["Authorization"] shouldBe "Bearer zai-test-key"
        call.body.contains("\"model\":\"glm-5.4\"") shouldBe true
    }

    @Test
    fun `NVIDIA NIM uses its hosted OpenAI compatible endpoint and model ID`() {
        val profile = AiProfile(id = "nim", name = "NVIDIA NIM", kind = AiProviderKind.NVIDIA_NIM.id)
        val call = AiProtocols.buildCall(
            profile = profile,
            apiKey = "nim-test-key",
            message = ChatMessage(system = "Translate accurately.", user = "Hello"),
            useVision = false,
        )

        call.url shouldBe "https://integrate.api.nvidia.com/v1/chat/completions"
        call.headers["Authorization"] shouldBe "Bearer nim-test-key"
        call.body.contains("\"model\":\"nvidia/llama-3.3-nemotron-super-49b-v1.5\"") shouldBe true
    }

    @Test
    fun `retired provider choices are hidden without invalidating saved profile IDs`() {
        AiProviderKind.OPENROUTER.selectable shouldBe false
        AiProviderKind.MISTRAL.selectable shouldBe false
        AiProviderKind.fromId("openrouter") shouldBe AiProviderKind.OPENROUTER
        AiProviderKind.fromId("mistral") shouldBe AiProviderKind.MISTRAL
    }
}
