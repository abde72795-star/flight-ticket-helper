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
                "Com" to 0.45f,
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

    @Test
    fun `only a line in the page margin can be a logo`() {
        val lines = listOf("ELFTOON" to 0.49f, "ELFTOON" to 0.49f)
        LogoNoise.noise(lines, LogoNoise.Memory()) { it == 0 } shouldBe setOf(0)
        LogoNoise.noise(lines, LogoNoise.Memory()) { false } shouldBe emptySet()
    }

    @Test
    fun `margin is measured from the nearest page edge`() {
        // 800 x 9495 page: margin is 120 px.
        LogoNoise.inMargin(20, 4000, 200, 4040, 800, 9495) shouldBe true // left edge
        LogoNoise.inMargin(600, 4000, 790, 4040, 800, 9495) shouldBe true // right edge
        LogoNoise.inMargin(300, 30, 500, 80, 800, 9495) shouldBe true // top edge
        LogoNoise.inMargin(300, 4000, 500, 4040, 800, 9495) shouldBe false // middle
    }

    @Test
    fun `a site name with a misread ending is a logo in the margin`() {
        LogoNoise.looksLikeSite("MANGAYY.ORe") shouldBe true
        LogoNoise.looksLikeSite("QiSCANS.ORG") shouldBe true
        LogoNoise.looksLikeSite("Wait. Now") shouldBe false
        LogoNoise.looksLikeSite("I SEE.") shouldBe false
        LogoNoise.noise(listOf("MANGAYY.ORe" to 0.9f, "HELLO THERE" to 0.9f), LogoNoise.Memory()) shouldBe setOf(0)
        LogoNoise.noise(listOf("MANGAYY.ORe" to 0.9f), LogoNoise.Memory()) { false } shouldBe emptySet()
    }

    @Test
    fun `a lone misread dot-com in the margin is dropped, words like COME are kept`() {
        val lines = listOf("Com" to 0.66f, "COm" to 0.44f, "Comy" to 0.48f, "COME" to 0.5f, "COW" to 0.5f, "Com" to 0.9f)
        LogoNoise.noise(lines, LogoNoise.Memory(), domainTails = true) shouldBe setOf(0, 1, 2)
        LogoNoise.noise(lines, LogoNoise.Memory(), domainTails = true) { false } shouldBe emptySet()
        LogoNoise.noise(listOf("Com" to 0.66f), LogoNoise.Memory()) shouldBe emptySet()
    }
}
// KMK <--
