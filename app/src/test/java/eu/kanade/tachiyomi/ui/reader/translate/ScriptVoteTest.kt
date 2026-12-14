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
}
