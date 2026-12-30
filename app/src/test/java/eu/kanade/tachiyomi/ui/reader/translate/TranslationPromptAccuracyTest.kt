package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranslationPromptAccuracyTest {
    @Test
    fun `arabic comic prompt protects indexed dialogue and complete short replies`() {
        val prompt = LlmPrompt.system(
            PromptOptions(
                source = "ja",
                target = "ar",
                template = StyleTemplate.NATURAL,
                customStyle = "",
                profileInstructions = "",
                withImage = false,
            ),
        )

        assertTrue(prompt.contains("Every index is one independent dialogue block"))
        assertTrue(prompt.contains("Never omit short replies"))
        assertTrue(prompt.contains("consistent Arabic transliteration"))
        assertTrue(prompt.contains("Never merge two indexes"))
    }
}
