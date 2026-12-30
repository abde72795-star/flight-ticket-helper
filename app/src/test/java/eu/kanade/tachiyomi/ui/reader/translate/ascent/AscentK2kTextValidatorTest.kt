package eu.kanade.tachiyomi.ui.reader.translate.ascent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AscentK2kTextValidatorTest {

    @Test
    fun rejectsBlankText() {
        assertFalse(AscentK2kTextValidator.isValid(""))
        assertFalse(AscentK2kTextValidator.isValid(" \t\n"))
    }

    @Test
    fun acceptsLatinAndExtendedLatinWords() {
        assertTrue(AscentK2kTextValidator.isValid("Hello"))
        assertTrue(AscentK2kTextValidator.isValid("café"))
        assertTrue(AscentK2kTextValidator.isValid("co-operate"))
        assertTrue(AscentK2kTextValidator.isValid("l'été"))
    }

    @Test
    fun rejectsCharactersInTheSourceUnsupportedScriptInterval() {
        assertFalse(AscentK2kTextValidator.isValid("α"))
        assertFalse(AscentK2kTextValidator.isValid("مرحبا"))
        assertFalse(AscentK2kTextValidator.isValid("क"))
        assertFalse(AscentK2kTextValidator.isValid("⁰"))
    }

    @Test
    fun sourceGateDoesNotRejectCjkOutsideItsExplicitRejectedCodeUnitRange() {
        assertTrue(AscentK2kTextValidator.isValid("日本語"))
    }

    @Test
    fun rejectsDirectLetterDigitAndDigitLetterTransitions() {
        assertFalse(AscentK2kTextValidator.isValid("abc1"))
        assertFalse(AscentK2kTextValidator.isValid("1abc"))
        assertFalse(AscentK2kTextValidator.isValid("A9"))
        assertFalse(AscentK2kTextValidator.isValid("9A"))
    }

    @Test
    fun acceptsDigitsSeparatedFromLettersByPunctuationOrWhitespace() {
        assertTrue(AscentK2kTextValidator.isValid("abc 123"))
        assertTrue(AscentK2kTextValidator.isValid("abc-123"))
        assertTrue(AscentK2kTextValidator.isValid("123, abc"))
        assertTrue(AscentK2kTextValidator.isValid("123"))
    }

    @Test
    fun sourceRejectsTheCompleteInclusiveUnicodeIntervalAndAllowsItsNeighbours() {
        assertTrue(AscentK2kTextValidator.isValid("\u024f"))
        assertFalse(AscentK2kTextValidator.isValid("\u0250"))
        assertFalse(AscentK2kTextValidator.isValid("\u1fff"))
        assertFalse(AscentK2kTextValidator.isValid("\u2000"))
        assertFalse(AscentK2kTextValidator.isValid("\u206f"))
        assertFalse(AscentK2kTextValidator.isValid("\u2070"))
        assertTrue(AscentK2kTextValidator.isValid("\u2071"))
        assertTrue(AscentK2kTextValidator.isValid("😀"))
    }
}
