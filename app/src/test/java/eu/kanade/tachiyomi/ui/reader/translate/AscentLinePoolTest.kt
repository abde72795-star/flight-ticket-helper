package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentLinePoolTest {

    @Test
    fun `the pool follows the fast cores, within two and six`() {
        AscentLinePool.threadCount(listOf(18L, 18L, 18L, 18L, 24L, 24L, 24L, 30L), 8) shouldBe 4
        AscentLinePool.threadCount(listOf(18L, 18L, 18L, 18L, 18L, 18L, 18L, 30L), 8) shouldBe 2
        AscentLinePool.threadCount(listOf(20L, 20L, 20L, 20L), 4) shouldBe 4
        AscentLinePool.threadCount(emptyList(), 8) shouldBe 6
    }

    @Test
    fun `results keep the order of the items`() {
        AscentLinePool.map((1..50).toList()) { it * 2 } shouldBe (1..50).map { it * 2 }
    }

    @Test
    fun `a failed read is thrown as it was`() {
        val thrown = runCatching { AscentLinePool.map(listOf(1, 2, 3)) { check(it != 2) { "bad line" } } }
        thrown.exceptionOrNull()?.message shouldBe "bad line"
    }
}
// KMK <--
