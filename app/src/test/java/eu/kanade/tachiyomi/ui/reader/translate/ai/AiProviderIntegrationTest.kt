package eu.kanade.tachiyomi.ui.reader.translate.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AiProviderIntegrationTest {

    @Test
    fun `provider presets include ZAI and NVIDIA NIM but not retired providers`() {
        val ids = AiProviderKind.entries.map { it.id }

        assertTrue("zai" in ids)
        assertTrue("nvidia-nim" in ids)
        assertFalse("mistral" in ids)
        assertFalse("openrouter" in ids)
    }

    @Test
    fun `ZAI profile builds the documented chat completions request`() {
        val profile = AiProfile(id = "zai", name = "Z.AI", kind = AiProviderKind.ZAI.id)

        assertEquals("https://api.z.ai/api/paas/v4", profile.effectiveBaseUrl)
        assertEquals("glm-4.7-flash", profile.effectiveModel)

        val call = AiProtocols.buildCall(
            profile = profile,
            apiKey = "zai-test-key",
            message = ChatMessage("Translate faithfully.", "Hello"),
            useVision = false,
        )

        assertEquals("https://api.z.ai/api/paas/v4/chat/completions", call.url)
        assertEquals("Bearer zai-test-key", call.headers["Authorization"])
        assertTrue(call.body.contains("\"model\":\"glm-4.7-flash\""))
    }

    @Test
    fun `NVIDIA NIM profile builds the hosted GLM flash request`() {
        val profile = AiProfile(id = "nim", name = "NVIDIA NIM", kind = AiProviderKind.NVIDIA_NIM.id)

        assertEquals("https://integrate.api.nvidia.com/v1", profile.effectiveBaseUrl)
        assertEquals("z-ai/glm-5.3-flash", profile.effectiveModel)
        assertEquals(profile.effectiveModel, profile.effectiveVisionModel)

        val call = AiProtocols.buildCall(
            profile = profile,
            apiKey = "nvapi-test-key",
            message = ChatMessage("Translate faithfully.", "Hello"),
            useVision = false,
        )

        assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", call.url)
        assertEquals("Bearer nvapi-test-key", call.headers["Authorization"])
        assertTrue(call.body.contains("\"model\":\"z-ai/glm-5.3-flash\""))
    }

    @Test
    fun `retired provider profiles remain readable as custom profiles without losing endpoint`() {
        val oldMistral = AiProfile(
            id = "old-mistral",
            name = "My Mistral profile",
            kind = "mistral",
            baseUrl = "https://api.mistral.ai/v1",
            model = "mistral-small-latest",
        )
        val oldOpenRouter = AiProfile(
            id = "old-openrouter",
            name = "My OpenRouter profile",
            kind = "openrouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "some/model",
        )

        assertEquals(AiProviderKind.CUSTOM, oldMistral.providerKind)
        assertEquals("https://api.mistral.ai/v1", oldMistral.effectiveBaseUrl)
        assertEquals("mistral-small-latest", oldMistral.effectiveModel)
        assertEquals(AiProviderKind.CUSTOM, oldOpenRouter.providerKind)
        assertEquals("https://openrouter.ai/api/v1", oldOpenRouter.effectiveBaseUrl)
        assertEquals("some/model", oldOpenRouter.effectiveModel)
    }
}
