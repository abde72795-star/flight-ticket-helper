package eu.kanade.tachiyomi.ui.reader.translate

// KMK -->
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AscentScriptCheckTest {

    @Test
    fun `chinese speech bears out a chinese source`() {
        val texts = listOf("你到底想要什么？", "我只是想回家而已", "别再跟着我了")

        AscentScriptCheck.bears(Script.CHINESE, texts) shouldBe AscentScriptCheck.Verdict.YES
    }

    @Test
    fun `japanese lettering does not bear out a chinese source`() {
        val texts = listOf("どうしてそんなことをするの", "わたしはかえりたいだけなのに", "先生")

        AscentScriptCheck.bears(Script.CHINESE, texts) shouldBe AscentScriptCheck.Verdict.NO
        AscentScriptCheck.bears(Script.JAPANESE, texts) shouldBe AscentScriptCheck.Verdict.YES
    }

    @Test
    fun `a translated page under a chinese source is plainly latin`() {
        val texts = listOf("WHAT EXACTLY DO YOU WANT FROM ME?", "I ONLY WANT TO GO HOME NOW.")

        AscentScriptCheck.bears(Script.CHINESE, texts) shouldBe AscentScriptCheck.Verdict.LATIN
    }

    @Test
    fun `a few letters decide nothing and a repeated effect counts once`() {
        AscentScriptCheck.bears(Script.CHINESE, listOf("什么")) shouldBe AscentScriptCheck.Verdict.UNSURE
        AscentScriptCheck.bears(Script.CHINESE, List(20) { "轰轰" }) shouldBe AscentScriptCheck.Verdict.UNSURE
    }
}
// KMK <--
