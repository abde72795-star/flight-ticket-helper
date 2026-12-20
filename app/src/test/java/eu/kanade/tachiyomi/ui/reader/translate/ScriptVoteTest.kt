package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class ScriptVoteTest {

    @AfterEach
    fun clearVotes() {
        ScriptVote.clearAllForTests()
    }

    @Test
    fun `three agreeing pages settle only their own manga script`() {
        repeat(3) { ScriptVote.record(101L, Script.JAPANESE) }
        ScriptVote.settled(101L) shouldBe Script.JAPANESE
        ScriptVote.settled(202L) shouldBe null
    }

    @Test
    fun `different manga votes cannot overwrite one another`() {
        repeat(3) { ScriptVote.record(101L, Script.JAPANESE) }
        repeat(3) { ScriptVote.record(202L, Script.KOREAN) }
        ScriptVote.settled(101L) shouldBe Script.JAPANESE
        ScriptVote.settled(202L) shouldBe Script.KOREAN
    }

    @Test
    fun `a conflicting page restarts the three page window`() {
        repeat(2) { ScriptVote.record(101L, Script.JAPANESE) }
        ScriptVote.settled(101L) shouldBe null
        ScriptVote.record(101L, Script.KOREAN)
        ScriptVote.settled(101L) shouldBe null
        repeat(2) { ScriptVote.record(101L, Script.KOREAN) }
        ScriptVote.settled(101L) shouldBe Script.KOREAN
    }

    // KMK -->
    @Test
    fun `latin settles too so later slices skip the other recognisers`() {
        repeat(3) { ScriptVote.record(7L, Script.LATIN) }
        ScriptVote.settled(7L) shouldBe Script.LATIN
    }

    @Test
    fun `blank slices probe after four then after eight then sixteen`() {
        repeat(3) { ScriptVote.record(7L, Script.LATIN) }
        List(4) { ScriptVote.noteBlank(7L) } shouldBe listOf(false, false, false, true)
        List(8) { ScriptVote.noteBlank(7L) } shouldBe List(7) { false } + true
        List(16) { ScriptVote.noteBlank(7L) } shouldBe List(15) { false } + true
        List(16) { ScriptVote.noteBlank(7L) } shouldBe List(15) { false } + true
    }

    @Test
    fun `text found starts the probe schedule over`() {
        repeat(3) { ScriptVote.record(7L, Script.LATIN) }
        List(4) { ScriptVote.noteBlank(7L) }.last() shouldBe true
        ScriptVote.noteText(7L)
        List(4) { ScriptVote.noteBlank(7L) } shouldBe listOf(false, false, false, true)
    }
    // KMK <--
}
