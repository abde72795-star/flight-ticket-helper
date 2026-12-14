package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ScriptVoteTest {

    @Test
    fun `three consecutive Latin pages settle just like CJK scripts`() {
        val series = 8_721_003L
        ScriptVote.forget(series)
        repeat(3) { ScriptVote.record(series, Script.LATIN) }
        assertEquals(Script.LATIN, ScriptVote.settled(series))
        ScriptVote.forget(series)
    }

    @Test
    fun `script votes remain isolated between manga series`() {
        val first = 8_721_004L
        val second = 8_721_005L
        ScriptVote.forget(first)
        ScriptVote.forget(second)
        repeat(3) { ScriptVote.record(first, Script.JAPANESE) }
        repeat(3) { ScriptVote.record(second, Script.KOREAN) }
        assertEquals(Script.JAPANESE, ScriptVote.settled(first))
        assertEquals(Script.KOREAN, ScriptVote.settled(second))
        assertNull(ScriptVote.settled(8_721_006L))
        ScriptVote.forget(first)
        ScriptVote.forget(second)
    }
}
