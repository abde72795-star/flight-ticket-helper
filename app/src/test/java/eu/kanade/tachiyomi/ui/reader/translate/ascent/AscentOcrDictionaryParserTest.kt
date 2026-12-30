package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentOcrDictionaryParserTest {

    @Test
    fun testParsesExactCharacterDictionarySection() {
        AscentOcrDictionaryParser.parse(
            "version: 1\n  character_dict:\n  - A\n  - B\nother: value\n",
        ) shouldBe listOf("A", "B")
    }

    @Test
    fun testNormalizesCrLfAndUnescapesYamlSingleQuotedEntries() {
        AscentOcrDictionaryParser.parse(
            "header: value\r\n  character_dict:\r\n  - 'can''t'\r\n  - 'quoted value'\r\n",
        ) shouldBe listOf("can't", "quoted value")
    }

    @Test
    fun testStopsAtFirstNonListLineInsteadOfReadingLaterEntries() {
        AscentOcrDictionaryParser.parse(
            "  character_dict:\n  - A\n    - B\n  - C\n",
        ) shouldBe listOf("A")
    }

    @Test
    fun testHeaderIndentAndListPrefixMustMatchSourceExactly() {
        AscentOcrDictionaryParser.parse(
            " character_dict:\n  - ignored\n",
        ) shouldBe null
        AscentOcrDictionaryParser.parse(
            "  character_dict:\n\t  - ignored\n",
        ) shouldBe null
    }

    @Test
    fun testMissingHeaderOrEmptySectionReturnsNull() {
        AscentOcrDictionaryParser.parse("character_dict:\n- A\n") shouldBe null
        AscentOcrDictionaryParser.parse("  character_dict:\nother: value\n") shouldBe null
    }

    @Test
    fun testOnlySpaceCharactersAreTrimmedAtEntryBoundaries() {
        AscentOcrDictionaryParser.parse(
            "  character_dict:\n  -  A  \n  - \\tB\\t \n",
        ) shouldBe listOf("A", "\\tB\\t")
    }

    @Test
    fun testEmptyQuotedCharacterIsPreservedAsAnEntry() {
        AscentOcrDictionaryParser.parse("  character_dict:\n  - ''\n") shouldBe listOf("")
    }
}
