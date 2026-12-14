package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LookAlikeDigitsTest {

    @Test
    fun `numeric lookalikes between digits are repaired`() {
        LookAlikeDigits.fix("1O0") shouldBe "100"
        LookAlikeDigits.fix("2O26") shouldBe "2026"
        LookAlikeDigits.fix("1|0") shouldBe "110"
    }

    @Test
    fun `words names links and handles are preserved`() {
        LookAlikeDigits.fix("SOMEONE") shouldBe "SOMEONE"
        LookAlikeDigits.fix("TaEJu") shouldBe "TaEJu"
        LookAlikeDigits.fix("discord.gg/eGQ26r82UT") shouldBe "discord.gg/eGQ26r82UT"
        LookAlikeDigits.fix("@S21_user") shouldBe "@S21_user"
    }
}
