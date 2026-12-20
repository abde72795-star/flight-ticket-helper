package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class LatinOcrFixerTest {

    private val words = setOf(
        "we", "are", "going", "through", "difficult", "time", "chapter", "chose", "to", "stay", "faithful",
        "our", "free", "read", "policy", "necessary", "only", "enough", "pay", "sadly", "simply", "service",
        "escape", "access", "early", "people", "million", "approach", "everyone", "happy", "same", "game",
        "seem", "also", "is", "it", "website", "despite", "everything", "was", "once", "now", "who", "like",
        "statistic", "myself", "transition", "its", "the", "of", "raw", "price", "recent", "they", "many", "from",
        "pas", "timey", "done",
    )

    private fun fix(text: String) = LatinOcrFixer.fixWith(text, words)

    @Test
    fun `look-alike letters of a caps font are repaired`() {
        fix("WE ARE GOING THRDUGH DIFFICULT TIMEB") shouldBe "WE ARE GOING THROUGH DIFFICULT TIMES"
        fix("CHOGE TO GTAY FAITHFUL TO DUR FREE-TO-READ POLICH.") shouldBe "CHOSE TO STAY FAITHFUL TO OUR FREE-TO-READ POLICY."
        fix("NECEBBARY") shouldBe "NECESSARY"
        fix("DNLH ENDUGH TO PAH") shouldBe "ONLY ENOUGH TO PAY"
        fix("BADLH, ITG BIMPLH") shouldBe "SADLY, ITS SIMPLY"
        fix("EBLAPED FRDM") shouldBe "ESCAPED FROM"
        fix("EARLB ALCEBS") shouldBe "EARLY ACCESS"
        fix("WHO I9 BEHIND") shouldBe "WHO IS BEHIND"
        fix("STATISTICG MUGELF") shouldBe "STATISTICS MYSELF"
        fix("TRANSITIDNED") shouldBe "TRANSITIONED"
    }

    @Test
    fun `the more common word wins when two repairs are English`() {
        fix("TO PAB") shouldBe "TO PAY"
        fix("TIMEB") shouldBe "TIMES"
    }

    @Test
    fun `real words, names and mixed case are never changed`() {
        fix("GAME") shouldBe "GAME"
        fix("TAEJU") shouldBe "TAEJU"
        fix("DEmonicscAns") shouldBe "DEmonicscAns"
        fix("discord.gg/eGQ26r82UT") shouldBe "discord.gg/eGQ26r82UT"
        fix("2026") shouldBe "2026"
    }

    @Test
    fun `suffixes of known words count as words`() {
        LatinOcrFixer.isWord("chapters", words) shouldBe true
        LatinOcrFixer.isWord("millions", words) shouldBe true
        LatinOcrFixer.isWord("escaped", words) shouldBe true
        LatinOcrFixer.isWord("websites", words) shouldBe true
        LatinOcrFixer.isWord("recently", words) shouldBe true
        LatinOcrFixer.isWord("xylmn", words) shouldBe false
    }

    @Test
    fun `digits misread for a word are repaired from the words around them`() {
        val more = words + setOf("so", "she", "fine", "think", "am")
        LatinOcrFixer.fixWith("...50 SHE'S FINE.", more) shouldBe "...SO SHE'S FINE."
        LatinOcrFixer.fixWith("1 THINK SO.", more) shouldBe "I THINK SO."
        LatinOcrFixer.fixWith("1HE TIME", more) shouldBe "THE TIME"
        LatinOcrFixer.fixWith("50 PEOPLE CAME", more) shouldBe "50 PEOPLE CAME"
    }

    @Test
    fun `one stray accent on an English capital word is dropped`() {
        fix("WE ARE DÓNE") shouldBe "WE ARE DONE"
        fix("THE GAMÉ") shouldBe "THE GAME"
        // two accents, or a plain form that is no English word, stay as they are
        LatinOcrFixer.dropStrayAccents("CAFÉ", words) shouldBe "CAFÉ"
        LatinOcrFixer.dropStrayAccents("ÉTÉS", words) shouldBe "ÉTÉS"
    }

    @Test
    fun `a lone small letter in a capital word is raised in capitals text`() {
        LatinOcrFixer.capitaliseStrays("THANK YOu, MY ASS!") shouldBe "THANK YOU, MY ASS!"
        LatinOcrFixer.capitaliseStrays("Thank you, McDonald") shouldBe "Thank you, McDonald"
        LatinOcrFixer.capitaliseStrays("HELLO McD") shouldBe "HELLO McD"
    }
}
// KMK <--
