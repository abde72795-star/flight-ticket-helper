package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageContextTest {

    private val long = "x".repeat(120)

    /** [length] characters of short words, so the line is not mistaken for run-on garbage. */
    private fun words(length: Int, letter: Char) =
        String(CharArray(length) { if (it % 5 == 4 && it < length - 1) ' ' else letter })

    @Test
    fun `the first page of a chapter has no context and is not held back`() {
        PageContext().select(PageRef(1, 0), listOf("Hello")).shouldBeEmpty()
    }

    @Test
    fun `a short page borrows the nearest earlier lines of its chapter`() {
        val context = PageContext()
        context.record(PageRef(1, 0), listOf(words(60, 'A') to "a1", words(250, 'B') to "b1"))
        context.record(PageRef(1, 1), listOf(words(30, 'C') to "c1"))
        val picked = context.select(PageRef(1, 2), listOf(words(40, 'D')))
        // 40 own + 30 + 250 passes the 240 wanted: the nearest two lines, in reading order, the older one left out
        picked.map { it.translation } shouldBe listOf("b1", "c1")
    }

    @Test
    fun `a page with enough text of its own still gets the nearest earlier lines`() {
        val context = PageContext()
        context.record(PageRef(1, 0), listOf("Hello" to "مرحبا"))
        context.select(PageRef(1, 1), listOf(long)).map { it.source } shouldBe listOf("Hello")
    }

    @Test
    fun `chapters never share context`() {
        val context = PageContext()
        context.record(PageRef(1, 5), listOf("Last words of chapter one" to "ترجمة"))
        context.select(PageRef(2, 0), listOf("Hi")).shouldBeEmpty()
    }

    @Test
    fun `lines of later pages that were already read are used when nothing came before`() {
        val context = PageContext()
        context.record(PageRef(1, 4), listOf("Later page text" to "نص لاحق"))
        context.select(PageRef(1, 3), listOf("Hi")).map { it.translation } shouldBe listOf("نص لاحق")
    }

    @Test
    fun `retranslating a page does not feed it its own old lines`() {
        val context = PageContext()
        context.record(PageRef(1, 2), listOf("Same text" to "old"))
        context.select(PageRef(1, 2), listOf("Same text")).shouldBeEmpty()
        context.record(PageRef(1, 2), listOf("Same text" to "new"))
        context.select(PageRef(1, 3), listOf("Hi")).map { it.translation } shouldBe listOf("new")
    }

    @Test
    fun `blank translations are not kept`() {
        val context = PageContext()
        context.record(PageRef(1, 0), listOf("Hello" to "", "Bye" to "وداعا"))
        context.select(PageRef(1, 1), listOf("Hi")).map { it.source } shouldBe listOf("Bye")
    }

    @Test
    fun `old chapters are dropped`() {
        val context = PageContext(maxChapters = 2)
        context.record(PageRef(1, 0), listOf("one" to "1"))
        context.record(PageRef(2, 0), listOf("two" to "2"))
        context.record(PageRef(3, 0), listOf("three" to "3"))
        context.select(PageRef(1, 1), listOf("Hi")).shouldBeEmpty()
    }

    @Test
    fun `the prompt carries context only when there is some`() {
        val options = PromptOptions("en", "ar", StyleTemplate.CUSTOM, "", "", false)
        LlmPrompt.system(options).contains("The user message may also hold CONTEXT:") shouldBe false
        LlmPrompt.system(options.copy(withContext = true)).contains("The user message may also hold CONTEXT:") shouldBe true
        LlmPrompt.user(listOf("Hi"), emptyList()) shouldBe LlmPrompt.user(listOf("Hi"))
        val user = LlmPrompt.user(listOf("Hi"), listOf("Hello" to "مرحبا"))
        user.startsWith("CONTEXT") shouldBe true
        user.contains("TRANSLATE: ") shouldBe true
    }

    // KMK -->
    @Test
    fun `scanlator credits are not kept as context`() {
        val context = PageContext()
        context.record(PageRef(1, 0), listOf("STORY RA ART MOMOSE" to "credits", "Hello there my friend" to "hi"))
        context.select(PageRef(1, 1), listOf("x")).map { it.translation } shouldBe listOf("hi")
        PageContext.looksLikeCredit("Translated by Some Team") shouldBe true
        PageContext.looksLikeCredit("The art of war") shouldBe false
    }

    @Test
    fun `run-on readings and untranslated lines are not kept as context`() {
        PageContext.looksUnreliable("ARE LEAVING. I CAN'T STAYARELEAVIYOURSPOILSYOURSPOILS", "x") shouldBe true
        PageContext.looksUnreliable("KAOCK", "KAOCK") shouldBe true
        PageContext.looksUnreliable("MM", "mm") shouldBe true
        PageContext.looksUnreliable("KNOCK", "طرق") shouldBe false
        PageContext.looksUnreliable("I NEED TO MOVE.", "عليّ أن أتحرك.") shouldBe false
    }
    // KMK <--
}
