package eu.kanade.tachiyomi.ui.reader.translate.ascent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentRuntimeOptionsTest {

    @Test
    fun testReadsExactCommaSeparatedOptionValues() {
        val options = AscentRuntimeOptions("quick=1,threads=4,max=700000,sure=0.91")
        options.value("quick") shouldBe "1"
        options.integer("threads", 2) shouldBe 4
        options.integer("max", 1) shouldBe 700_000
        options.decimal("sure", 0.97f) shouldBe 0.91f
    }

    @Test
    fun testFirstMatchingKeyWinsAndUnrelatedSegmentsAreIgnored() {
        val options = AscentRuntimeOptions("threading=8,threads=3,threads=5,spin=0")
        options.integer("threads", 2) shouldBe 3
        options.boolean("spin", true) shouldBe false
        options.boolean("block", true) shouldBe true
    }

    @Test
    fun testQuickCanUseTheSourceCallersDefaultWhenNoOverrideIsPresent() {
        val options = AscentRuntimeOptions("")
        options.boolean("quick", true) shouldBe true
        options.boolean("quick", false) shouldBe false
    }

    @Test
    fun testValuesAreNotTrimmedAndOnlyExactOneEnablesBooleanOptions() {
        val options = AscentRuntimeOptions("quick= 1,block=true,spin=1")
        options.boolean("quick", false) shouldBe false
        options.boolean("block", false) shouldBe false
        options.boolean("spin", false) shouldBe true
    }
}
