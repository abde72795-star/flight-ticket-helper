package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GoogleBatchTest {
    @Test
    fun `html escape and unescape round trip`() {
        val text = "A & B <3 > C"
        GoogleBatch.unescapeHtml(GoogleBatch.escapeHtml(text)) shouldBe text
        GoogleBatch.escapeHtml(text) shouldBe "A &amp; B &lt;3 &gt; C"
    }

    @Test
    fun `answer entities become characters`() {
        GoogleBatch.unescapeHtml("it&#39;s &quot;ok&quot; &#x41;&amp;&lt;") shouldBe "it's \"ok\" A&<"
        GoogleBatch.unescapeHtml("&unknown; &#99999999;") shouldBe "&unknown; &#99999999;"
        GoogleBatch.unescapeHtml("no entity") shouldBe "no entity"
    }

    @Test
    fun `groups skip blank texts and respect the limits`() {
        GoogleBatch.groups(listOf("a", " ", "b", "")) shouldBe listOf(listOf(0, 2))
        GoogleBatch.groups(List(7) { "x" }, maxItems = 3) shouldBe listOf(listOf(0, 1, 2), listOf(3, 4, 5), listOf(6))
        GoogleBatch.groups(listOf("a".repeat(30), "b".repeat(30), "c".repeat(30)), maxChars = 100) shouldBe
            listOf(listOf(0, 1), listOf(2))
        GoogleBatch.groups(listOf("a".repeat(500)), maxChars = 100) shouldBe listOf(listOf(0))
        GoogleBatch.groups(emptyList()) shouldBe emptyList()
    }

    @Test
    fun `breaker opens after three failures and tries again later`() {
        var now = 0L
        val breaker = GoogleBatch.Breaker(failuresToOpen = 3, openMs = 1_000L, clock = { now })
        breaker.failure()
        breaker.failure()
        breaker.isOpen() shouldBe false
        breaker.failure()
        breaker.isOpen() shouldBe true
        now = 999L
        breaker.isOpen() shouldBe true
        now = 1_000L
        breaker.isOpen() shouldBe false
        breaker.failure() // one more failure closes it again at once
        breaker.isOpen() shouldBe true
        now = 2_000L
        breaker.isOpen() shouldBe false
        breaker.success()
        breaker.failure()
        breaker.isOpen() shouldBe false
    }
}
// KMK <--
