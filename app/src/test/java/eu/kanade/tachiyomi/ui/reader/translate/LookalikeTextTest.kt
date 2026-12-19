package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LookalikeTextTest {

    @Test
    fun `a fifty before a pronoun is SO`() {
        LookalikeText.fix("...50 SHE'S FINE. GLAD TO HEAR THAT.") shouldBe "...SO SHE'S FINE. GLAD TO HEAR THAT."
        LookalikeText.fix("50 YOU KNEW?") shouldBe "SO YOU KNEW?"
    }

    @Test
    fun `a number stays a number before a noun or a unit`() {
        LookalikeText.fix("50 PEOPLE CAME") shouldBe "50 PEOPLE CAME"
        LookalikeText.fix("15 YEARS LATER") shouldBe "15 YEARS LATER"
        LookalikeText.fix("CHAPTER 15 THE END") shouldBe "CHAPTER 15 THE END"
        LookalikeText.fix("ONLY 50%") shouldBe "ONLY 50%"
        LookalikeText.fix("I HAVE 50 GOLD") shouldBe "I HAVE 50 GOLD"
    }

    @Test
    fun `a lone one before a verb is I`() {
        LookalikeText.fix("1 THINK SO.") shouldBe "I THINK SO."
        LookalikeText.fix("1'M FINE") shouldBe "I'M FINE"
        LookalikeText.fix("1 MORE TIME") shouldBe "1 MORE TIME"
    }

    @Test
    fun `letters inside a number become digits`() {
        LookalikeText.fix("10O COINS") shouldBe "100 COINS"
        LookalikeText.fix("PRICE \$5O") shouldBe "PRICE \$50"
        LookalikeText.fix("1O COINS") shouldBe "10 COINS"
    }

    @Test
    fun `mixed tokens without numeric evidence are left to the word list`() {
        LookalikeText.fix("5O WHAT") shouldBe "5O WHAT"
        LookalikeText.fix("HELLO WORLD") shouldBe "HELLO WORLD"
        LookalikeText.fix("B52 BOMBER") shouldBe "B52 BOMBER"
    }
}
// KMK <--
