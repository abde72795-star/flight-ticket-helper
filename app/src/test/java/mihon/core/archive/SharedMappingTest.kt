package mihon.core.archive

// KMK -->
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.IOException

class SharedMappingTest {

    @Test
    fun `the mapping outlives close while a stream is open`() {
        var unmaps = 0
        val mapping = SharedMapping { unmaps++ }
        mapping.acquire()
        mapping.close()
        unmaps shouldBe 0
        shouldThrow<IOException> { mapping.acquire() }
        mapping.release()
        unmaps shouldBe 1
        mapping.close()
        unmaps shouldBe 1
    }
}
// KMK <--
