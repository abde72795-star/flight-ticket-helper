package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BoundedLruCollectionsTest {

    @Test
    fun aThousandPagesNeverGrowPastTheLimit() {
        val set = BoundedLruSet<String>(64)
        val map = BoundedLruMap<String, String>(32)
        repeat(1000) {
            set.add("page-$it")
            map["page-$it"] = "key-$it"
        }
        set.size shouldBe 64
        map.size shouldBe 32
        ("page-999" in set) shouldBe true
        ("page-0" in set) shouldBe false
        map["page-999"] shouldBe "key-999"
        map["page-0"] shouldBe null
    }

    @Test
    fun aReadKeyOutlivesAnUnreadOne() {
        val set = BoundedLruSet<String>(2)
        set.add("a")
        set.add("b")
        ("a" in set) shouldBe true
        set.add("c")
        ("a" in set) shouldBe true
        ("b" in set) shouldBe false
    }

    @Test
    fun clearingForgetsOldMarkers() {
        val set = BoundedLruSet<String>(8)
        val map = BoundedLruMap<String, String>(8)
        set.add("a")
        map["a"] = "b"
        set.clear()
        map.clear()
        set.size shouldBe 0
        map.size shouldBe 0
    }
}
// KMK <--
