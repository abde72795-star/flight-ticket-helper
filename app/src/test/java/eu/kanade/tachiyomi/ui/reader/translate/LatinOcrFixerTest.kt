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
    fun `two-letter names stay and a capital I for L is mended`() {
        val dictionary = setOf("my", "su", "class", "from", "next")
        LatinOcrFixer.fixWith("NEXT. SU MU FROM CIASS", dictionary) shouldBe "NEXT. SU MU FROM CLASS"
    }

    @Test
    fun `look-alike letters of a caps font are repaired`() {
        fix("WE ARE GOING THRDUGH DIFFICULT TIMEB") shouldBe "WE ARE GOING THROUGH DIFFICULT TIMES"
        // G/S is ambiguous in names and longer words; safe dictionary repairs still run on other tokens.
        fix("CHOGE TO GTAY FAITHFUL TO DUR FREE-TO-READ POLICH.") shouldBe "CHOGE TO GTAY FAITHFUL TO OUR FREE-TO-READ POLICY."
        fix("NECEBBARY") shouldBe "NECESSARY"
        fix("DNLH ENDUGH TO PAH") shouldBe "ONLY ENOUGH TO PAY"
        fix("BADLH, ITG BIMPLH") shouldBe "SADLY, ITS SIMPLY"
        fix("EBLAPED FRDM") shouldBe "ESCAPED FROM"
        fix("EARLB ALCEBS") shouldBe "EARLY ACCESS"
        fix("WHO I9 BEHIND") shouldBe "WHO IS BEHIND"
        fix("STATISTICG MUGELF") shouldBe "STATISTICG MUGELF"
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
    fun `inmate is corrected only in the established martial artist term`() {
        LatinOcrFixer.fixWith(
            "AN INMATE MARTIAL ARTIST",
            setOf("an", "inmate", "martial", "artist"),
        ) shouldBe "AN INNATE MARTIAL ARTIST"
        LatinOcrFixer.fixWith(
            "THE INMATE IS HERE",
            setOf("the", "inmate", "is", "here"),
        ) shouldBe "THE INMATE IS HERE"
    }

    @Test
    fun `names contractions compounds and glued pronouns are handled conservatively`() {
        val dictionary = setOf(
            "shen", "was", "an", "accomplice", "when", "the", "li", "family", "tried", "to", "kill",
            "me", "did", "warn", "you", "after", "ward", "that", "wanted", "like", "were", "there",
        )
        LatinOcrFixer.fixWith("SHEN RONG WAS AN ACCOMPLICE", dictionary) shouldBe "SHEN RONG WAS AN ACCOMPLICE"
        LatinOcrFixer.fixWith("SHEN RONG WAS AN ACCOMPLICE. DIDN'T I WARN YOU?", dictionary) shouldBe
            "SHEN RONG WAS AN ACCOMPLICE. DIDN'T I WARN YOU?"
        LatinOcrFixer.fixWith("AFTERWARD WE WERE THERE", dictionary) shouldBe "AFTERWARD WE WERE THERE"
        LatinOcrFixer.fixWith("THATI WANTED TO STAY", dictionary) shouldBe "THAT I WANTED TO STAY"
        LatinOcrFixer.fixWith("LIKEA MAN", dictionary) shouldBe "LIKE A MAN"
        LatinOcrFixer.fixWith("RONG", setOf("rons", "ron")) shouldBe "RONG"
        LatinOcrFixer.fixWith("CHOGE", setOf("choke", "chose")) shouldBe "CHOGE"
        LatinOcrFixer.fixWith("INNATE MARTIAL ARTIST", setOf("martial", "artist")) shouldBe
            "INNATE MARTIAL ARTIST"
        LatinOcrFixer.fixWith(
            "IT'S QUITE INCONVENIENT FOR OUTSIDERS LIKE ME.",
            setOf("it", "quite", "for", "outsiders", "like", "me"),
        ) shouldBe "IT'S QUITE INCONVENIENT FOR OUTSIDERS LIKE ME."
        LatinOcrFixer.fixWith(
            "ONLY MAJOR FACTICONS HAVE IT",
            setOf("only", "major", "have", "it", "factions"),
        ) shouldBe "ONLY MAJOR FACTIONS HAVE IT"
    }

    @Test
    fun commonDialogueWordBoundariesAreRestoredWithoutChangingProtectedWords() {
        LatinOcrFixer.fixWith("IT'S JUSTA BROKEN ARM", setOf("it", "just", "broken", "arm")) shouldBe
            "IT'S JUST A BROKEN ARM"
        LatinOcrFixer.fixWith(
            "EVENIF THE SHEN FAMILY IS STRONG",
            setOf("even", "if", "the", "shen", "family", "is", "strong"),
        ) shouldBe "EVEN IF THE SHEN FAMILY IS STRONG"
        LatinOcrFixer.fixWith(
            "GET YOUR NAMEIN THE CREDITS",
            setOf("get", "your", "name", "in", "the", "credits"),
        ) shouldBe "GET YOUR NAME IN THE CREDITS"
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
    fun `short real words are never turned into digits or other words`() {
        fix("TO STAY") shouldBe "TO STAY"
        fix("IS IT") shouldBe "IS IT"
        fix("IT IS") shouldBe "IT IS"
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

    private val spelling: Set<String> = linkedSetOf(
        "we", "are", "the", "is", "of", "to", "in", "it", "do", "not", "you", "and", "that", "this", "with", "have",
        "artifact", "further", "entire", "trying", "try", "remake", "remaking", "actually", "might", "attention",
        "welcome", "march", "marco", "grab", "big", "real", "threat", "done", "here", "hello", "world", "answer",
        "fur", "again", "now", "more", "any", "one", "anyone",
    )

    private fun mend(text: String) = LatinOcrFixer.fixWith(text, spelling)

    @Test
    fun `a word cut in two is joined and two words run together are split`() {
        mend("THE AR TIFACT IS HERE") shouldBe "THE ARTIFACT IS HERE"
        mend("FUR THER MORE") shouldBe "FURTHER MORE"
        mend("ACTUALLYIS THAT SO") shouldBe "ACTUALLY IS THAT SO"
        mend("WE MIGHTVE DONE IT") shouldBe "WE MIGHT'VE DONE IT"
        // two real words stay two words, even when their join is a word too
        mend("ANY ONE HERE NOW") shouldBe "ANY ONE HERE NOW"
    }

    @Test
    fun `one dropped, added or wrong letter is repaired when a single English word fits`() {
        mend("THE EWTIRE WORLD") shouldBe "THE ENTIRE WORLD"
        mend("WE ARE TRYNG AGAIN") shouldBe "WE ARE TRYING AGAIN"
        mend("REMAKNG THE ARTIFACT") shouldBe "REMAKING THE ARTIFACT"
        mend("PAY ATTENTICON NOW") shouldBe "PAY ATTENTION NOW"
    }

    @Test
    fun `names, forms of known words and mixed case are not respelled`() {
        mend("HELLO MARCO") shouldBe "HELLO MARCO"
        mend("THE N-NAMJOO IS HERE") shouldBe "THE N-NAMJOO IS HERE"
        mend("WE GRABBED IT") shouldBe "WE GRABBED IT"
        mend("an artifact is here") shouldBe "an artifact is here"
        mend("WE ARE HERE FOR NAMJOO") shouldBe "WE ARE HERE FOR NAMJOO"
    }

    @Test
    fun `a line with several misreadings still counts as English through its plain words`() {
        LatinOcrFixer.looksEnglish("THE AR TIFACT EWTIRE", spelling) shouldBe true
        LatinOcrFixer.looksEnglish("ESTA ES LA CASA", spelling) shouldBe false
    }
}
// KMK <--
