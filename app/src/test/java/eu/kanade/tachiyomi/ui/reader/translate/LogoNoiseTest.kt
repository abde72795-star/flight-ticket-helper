package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LogoNoiseTest {
    private fun noise(lines: List<Pair<String, Float?>>, memory: LogoNoise.Memory = LogoNoise.Memory()) =
        LogoNoise.noise(lines, memory)

    @Test
    fun `the logo and its misreadings are dropped, dialogue is kept`() {
        val found = noise(
            lines = listOf(
                "ELFTOON" to 0.49f,
                "Comm" to 0.45f,
                "BUT AFTER TAKING" to 0.72f,
                "EL T0ON" to 0.52f,
                "Comy" to 0.45f,
                "E TOON" to 0.50f,
                "FLFT0ON" to 0.48f,
                "Con" to 0.50f,
                "DON'T WORRY, I" to 0.77f,
            ),
        )
        found shouldBe setOf(0, 1, 3, 4, 5, 6, 7)
    }

    @Test
    fun `a confident line is never logo noise`() {
        noise(listOf("ELFTOON" to 0.9f, "COME" to 0.95f)) shouldBe emptySet()
    }

    @Test
    fun `two unsure short words alone are not enough`() {
        noise(listOf("Comm" to 0.45f, "Comy" to 0.45f)) shouldBe emptySet()
    }

    @Test
    fun `a spelling seen on an earlier page is recognised on its own`() {
        val memory = LogoNoise.Memory()
        noise(listOf("Comm" to 0.45f, "Comy" to 0.45f, "Com" to 0.5f), memory) shouldBe setOf(0, 1, 2)
        noise(listOf("Comy" to 0.5f, "HELLO" to 0.8f), memory) shouldBe setOf(0)
        memory.clear()
        noise(listOf("Comy" to 0.5f), memory) shouldBe emptySet()
    }

    @Test
    fun `lines without a confidence are kept`() {
        noise(listOf("ELFTOON" to null)) shouldBe emptySet()
    }
}
// KMK <--
