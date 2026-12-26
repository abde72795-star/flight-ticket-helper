package eu.kanade.tachiyomi.ui.reader.translate

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension

// KMK <--
@ExtendWith(RobolectricExtension::class)
// KMK -->
@Config(sdk = [34], application = android.app.Application::class)
class PaddleOcrMathTest {

    @Test
    fun `Manga detector and recogniser sessions remain distinct inside one repository`() {
        PaddleOcrMath.isDetectorSession(
            repository = PaddleOcrMath.MANGA_REPO,
            detectorRepository = PaddleOcrMath.MANGA_REPO,
            modelPath = "det/manga_det.onnx",
        ) shouldBe true
        PaddleOcrMath.isDetectorSession(
            repository = PaddleOcrMath.MANGA_REPO,
            detectorRepository = PaddleOcrMath.MANGA_REPO,
            modelPath = "rec/manga_rec.onnx",
        ) shouldBe false
        PaddleOcrMath.isDetectorSession(
            repository = PaddleOcrMath.V5_DET_REPO,
            detectorRepository = PaddleOcrMath.V5_DET_REPO,
            modelPath = "inference.onnx",
        ) shouldBe true
        PaddleOcrMath.isDetectorSession(
            repository = PaddleOcrMath.V5_DEFAULT_REC_REPO,
            detectorRepository = PaddleOcrMath.V5_DET_REPO,
            modelPath = "inference.onnx",
        ) shouldBe false
    }

    @Test
    fun `manga model URLs select pinned FP32 files for the ONNX CPU runtime`() {
        PaddleOcrMath.MANGA_REPO shouldBe "neavo/PP-OCRv6-Manga"
        PaddleOcrMath.MANGA_REVISION shouldBe "851eb0e"
        fun manga(file: String) = PaddleOcrMath.modelUrl(PaddleOcrMath.MANGA_REPO, PaddleOcrMath.MANGA_REVISION, file)
        manga("det/manga_det.onnx") shouldBe
            "https://huggingface.co/neavo/PP-OCRv6-Manga/resolve/851eb0e/det/manga_det.onnx"
        manga("rec/manga_rec.onnx") shouldBe
            "https://huggingface.co/neavo/PP-OCRv6-Manga/resolve/851eb0e/rec/manga_rec.onnx"
        manga("ppocrv6_dict.txt") shouldBe
            "https://huggingface.co/neavo/PP-OCRv6-Manga/resolve/851eb0e/ppocrv6_dict.txt"
    }

    @Test
    fun `horizontal Arabic rows sort right to left while Latin rows stay left to right`() {
        val english = listOf(
            TextBlock(android.graphics.Rect(10, 10, 60, 30), "Left"),
            TextBlock(android.graphics.Rect(100, 10, 150, 30), "Right"),
        )
        val arabic = listOf(
            TextBlock(android.graphics.Rect(10, 60, 60, 80), "يسار"),
            TextBlock(android.graphics.Rect(100, 60, 150, 80), "يمين"),
        )
        PaddleOcrMath.orderBlocks(english).map { it.text } shouldBe listOf("Left", "Right")
        PaddleOcrMath.orderBlocks(arabic).map { it.text } shouldBe listOf("يمين", "يسار")
    }

    @Test
    fun `mixed horizontal page preserves each row reading direction`() {
        val blocks = listOf(
            TextBlock(android.graphics.Rect(10, 10, 60, 30), "Left"),
            TextBlock(android.graphics.Rect(100, 10, 150, 30), "Right"),
            TextBlock(android.graphics.Rect(10, 60, 60, 80), "يسار"),
            TextBlock(android.graphics.Rect(100, 60, 150, 80), "يمين"),
        )
        PaddleOcrMath.orderBlocks(blocks).map { it.text } shouldBe listOf("Left", "Right", "يمين", "يسار")
    }

    @Test
    fun `horizontal Chinese rows retain left to right order`() {
        val chinese = listOf(
            TextBlock(android.graphics.Rect(10, 10, 60, 30), "左边"),
            TextBlock(android.graphics.Rect(100, 10, 150, 30), "右边"),
        )
        PaddleOcrMath.orderBlocks(chinese).map { it.text } shouldBe listOf("左边", "右边")
    }

    @Test
    fun `horizontal Chinese and English rows keep independent left to right order`() {
        val blocks = listOf(
            TextBlock(android.graphics.Rect(100, 10, 150, 30), "Right"),
            TextBlock(android.graphics.Rect(10, 10, 60, 30), "左边"),
            TextBlock(android.graphics.Rect(100, 60, 150, 80), "World"),
            TextBlock(android.graphics.Rect(10, 60, 60, 80), "Hello"),
        )
        PaddleOcrMath.orderBlocks(blocks).map { it.text } shouldBe listOf("左边", "Right", "Hello", "World")
    }

    @Test
    fun `adjacent horizontal Chinese fragments merge without inserted spaces`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(10, 10, 30, 30), "你"),
            TextBlock(android.graphics.Rect(34, 10, 54, 30), "好"),
            TextBlock(android.graphics.Rect(58, 10, 78, 30), "！"),
        )
        val merged = PaddleOcrMath.mergeLines(fragments)
        merged.size shouldBe 1
        merged.single().text shouldBe "你好！"
    }

    @Test
    fun `adjacent horizontal English word boxes preserve word spacing`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(10, 10, 48, 30), "Hello"),
            TextBlock(android.graphics.Rect(58, 10, 98, 30), "world"),
        )
        val merged = PaddleOcrMath.mergeLines(fragments)
        merged.size shouldBe 1
        merged.single().text shouldBe "Hello world"
    }

    @Test
    fun `mixed Chinese and English fragments preserve a readable boundary`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(10, 10, 50, 30), "你好"),
            TextBlock(android.graphics.Rect(55, 10, 105, 30), "friend"),
        )
        val merged = PaddleOcrMath.mergeLines(fragments)
        merged.size shouldBe 1
        merged.single().text shouldBe "你好 friend"
    }

    @Test
    fun `horizontal fragments cannot bridge two speech regions through a shared middle fragment`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(10, 10, 40, 30), "A"),
            TextBlock(android.graphics.Rect(44, 10, 74, 30), "B"),
            TextBlock(android.graphics.Rect(78, 10, 108, 30), "C"),
        )
        val merged = PaddleOcrMath.mergeLines(fragments) { first, second ->
            setOf(first.text, second.text) != setOf("A", "C")
        }
        merged.size shouldBe 2
        merged.map { it.text }.toSet() shouldBe setOf("AB", "C")
    }

    @Test
    fun `stacked dialogue lines cannot bridge separate regions transitively`() {
        val lines = listOf(
            TextBlock(android.graphics.Rect(10, 10, 110, 30), "A"),
            TextBlock(android.graphics.Rect(20, 34, 100, 54), "B"),
            TextBlock(android.graphics.Rect(10, 58, 110, 78), "C"),
        )
        val merged = PaddleOcrMath.mergeLines(lines) { first, second ->
            setOf(first.text, second.text) != setOf("A", "C")
        }
        merged.size shouldBe 2
        merged.map { it.text }.toSet() shouldBe setOf("A\nB", "C")
    }

    @Test
    fun `vertical columns cannot bridge separate balloons through a middle column`() {
        val columns = listOf(
            PaddleOcrMath.VerticalTextColumn(160, 10, 180, 150, "A"),
            PaddleOcrMath.VerticalTextColumn(130, 10, 150, 150, "B"),
            PaddleOcrMath.VerticalTextColumn(100, 10, 120, 150, "C"),
        )
        val merged = PaddleOcrMath.mergeVerticalColumnSegments(columns) { first, second ->
            setOf(first.text, second.text) != setOf("A", "C")
        }
        merged.size shouldBe 2
        merged.map { it.text }.toSet() shouldBe setOf("AB", "C")
    }

    @Test
    fun `horizontal fragments from different speech regions are not merged`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(10, 10, 50, 30), "Hello"),
            TextBlock(android.graphics.Rect(55, 10, 105, 30), "world"),
        )
        val merged = PaddleOcrMath.mergeLines(fragments) { _, _ -> false }
        merged.size shouldBe 2
    }

    @Test
    fun `short centered second line joins the same speech region`() {
        val lines = listOf(
            TextBlock(android.graphics.Rect(10, 10, 110, 30), "This is the first line"),
            TextBlock(android.graphics.Rect(48, 34, 82, 54), "centered"),
        )
        val merged = PaddleOcrMath.mergeLines(lines) { _, _ -> true }
        merged.size shouldBe 1
        merged.single().text shouldBe "This is the first line\ncentered"
    }

    @Test
    fun `overlapping stacked lines from separate speech regions stay separate`() {
        val lines = listOf(
            TextBlock(android.graphics.Rect(10, 10, 110, 30), "First balloon line"),
            TextBlock(android.graphics.Rect(20, 34, 100, 54), "Second balloon"),
        )
        val merged = PaddleOcrMath.mergeLines(lines) { _, _ -> false }
        merged.size shouldBe 2
    }

    @Test
    fun `stacked lines from separate speech regions stay separate`() {
        val lines = listOf(
            TextBlock(android.graphics.Rect(10, 10, 110, 30), "First balloon line"),
            TextBlock(android.graphics.Rect(48, 34, 82, 54), "Second balloon"),
        )
        val merged = PaddleOcrMath.mergeLines(lines) { _, _ -> false }
        merged.size shouldBe 2
    }

    @Test
    fun `translation normalization keeps CJK lines compact and separates mixed Latin lines`() {
        PaddleOcrMath.normalizeForTranslation("你好世界\n朋友") shouldBe "你好世界朋友"
        PaddleOcrMath.normalizeForTranslation("你好世界\nHello") shouldBe "你好世界 Hello"
        PaddleOcrMath.normalizeForTranslation("Hello\n你好世界") shouldBe "Hello 你好世界"
        PaddleOcrMath.normalizeForTranslation("Hello\nworld") shouldBe "Hello world"
    }

    @Test
    fun `translation normalization keeps punctuation attached across line breaks`() {
        PaddleOcrMath.normalizeForTranslation("你好\n！") shouldBe "你好！"
        PaddleOcrMath.normalizeForTranslation("Hello\n, world") shouldBe "Hello, world"
    }

    @Test
    fun `horizontal Japanese rows retain manga right to left order`() {
        val japanese = listOf(
            TextBlock(android.graphics.Rect(10, 10, 60, 30), "左の文"),
            TextBlock(android.graphics.Rect(100, 10, 150, 30), "右の文"),
        )
        PaddleOcrMath.orderBlocks(japanese).map { it.text } shouldBe listOf("右の文", "左の文")
    }

    @Test
    fun `horizontal English row remains left to right beside vertical CJK content`() {
        val blocks = listOf(
            TextBlock(android.graphics.Rect(200, 10, 224, 110), "縦列"),
            TextBlock(android.graphics.Rect(100, 20, 150, 40), "Right"),
            TextBlock(android.graphics.Rect(10, 20, 60, 40), "Left"),
        )
        PaddleOcrMath.orderBlocks(blocks).map { it.text } shouldBe listOf("縦列", "Left", "Right")
    }

    @Test
    fun `horizontal Chinese row remains left to right beside vertical CJK content`() {
        val blocks = listOf(
            TextBlock(android.graphics.Rect(200, 10, 224, 110), "縦列"),
            TextBlock(android.graphics.Rect(100, 20, 150, 40), "右边"),
            TextBlock(android.graphics.Rect(10, 20, 60, 40), "左边"),
        )
        PaddleOcrMath.orderBlocks(blocks).map { it.text } shouldBe listOf("縦列", "左边", "右边")
    }

    @Test
    fun `vertical CJK columns merge into one right to left sentence block`() {
        val columns = listOf(
            PaddleOcrMath.VerticalTextColumn(100, 10, 124, 150, "右の列"),
            PaddleOcrMath.VerticalTextColumn(70, 12, 94, 148, "左の列"),
        )
        val merged = PaddleOcrMath.mergeVerticalColumnSegments(columns)
        merged.size shouldBe 1
        merged.single().text shouldBe "右の列左の列"
        merged.single().left shouldBe 70
        merged.single().right shouldBe 124
    }

    @Test
    fun `separate vertical dialogue regions stay separate when far apart`() {
        val columns = listOf(
            PaddleOcrMath.VerticalTextColumn(200, 10, 224, 150, "first"),
            PaddleOcrMath.VerticalTextColumn(100, 10, 124, 150, "second"),
        )
        PaddleOcrMath.mergeVerticalColumnSegments(columns).size shouldBe 2
    }

    @Test
    fun `vertical fragments in one column join top to bottom before columns join right to left`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(100, 10, 124, 48), "右の"),
            TextBlock(android.graphics.Rect(101, 52, 123, 94), "列"),
            TextBlock(android.graphics.Rect(70, 10, 94, 94), "左の列"),
        )
        val merged = PaddleOcrMath.mergeVerticalColumns(fragments)
        merged.size shouldBe 1
        merged.single().text shouldBe "右の列左の列"
        merged.single().verticalSource shouldBe true
        merged.single().box.left shouldBe 70
        merged.single().box.right shouldBe 124
    }

    @Test
    fun `single narrow vertical column is retained and marked`() {
        val blocks = listOf(TextBlock(android.graphics.Rect(40, 10, 55, 110), "縦書き"))
        val merged = PaddleOcrMath.mergeVerticalColumns(blocks)
        merged.size shouldBe 1
        merged.single().verticalSource shouldBe true
        merged.single().text shouldBe "縦書き"
    }

    @Test
    fun `nearby vertical columns remain separate when image regions differ`() {
        val columns = listOf(
            PaddleOcrMath.VerticalTextColumn(100, 10, 124, 150, "右列"),
            PaddleOcrMath.VerticalTextColumn(70, 12, 94, 148, "左列"),
        )
        val merged = PaddleOcrMath.mergeVerticalColumnSegments(columns) { _, _ -> false }
        merged.size shouldBe 2
    }

    @Test
    fun `vertical columns merge when image regions identify the same speech balloon`() {
        val columns = listOf(
            PaddleOcrMath.VerticalTextColumn(100, 10, 124, 150, "右列"),
            PaddleOcrMath.VerticalTextColumn(70, 12, 94, 148, "左列"),
        )
        val merged = PaddleOcrMath.mergeVerticalColumnSegments(columns) { _, _ -> true }
        merged.size shouldBe 1
        merged.single().text shouldBe "右列左列"
    }

    @Test
    fun `vertical fragments do not join across different detected regions`() {
        val fragments = listOf(
            TextBlock(android.graphics.Rect(100, 10, 124, 48), "上"),
            TextBlock(android.graphics.Rect(101, 52, 123, 94), "下"),
        )
        val merged = PaddleOcrMath.mergeVerticalColumns(fragments) { _, _ -> false }
        merged.size shouldBe 2
    }

    @Test
    fun `dictionary is read from yml including space and dash items`() {
        val yml = """
            PostProcess:
              name: CTCLabelDecode
              character_dict:
              - a
              - '''
              - "\""
              - -
              -${' '}
              - b
            Other: 1
        """.trimIndent()
        PaddleOcrMath.parseDictionary(yml) shouldBe listOf("a", "'", "\"", "-", " ", "b")
    }

    @Test
    fun `ctc decode drops blanks and repeats`() {
        val dict = listOf("a", "b")
        fun step(c: Int) = FloatArray(4).also { it[c] = 0.9f }
        // blank a a blank a b b -> "aab"
        val (text, conf) = PaddleOcrMath.ctcDecode(arrayOf(step(0), step(1), step(1), step(0), step(1), step(2), step(2)), dict)
        text shouldBe "aab"
        (kotlin.math.abs(conf - 0.9f) < 0.001f) shouldBe true
    }

    @Test
    fun `last class is a space`() {
        val dict = listOf("a")
        val s = arrayOf(FloatArray(3).also { it[1] = 1f }, FloatArray(3).also { it[2] = 1f })
        PaddleOcrMath.ctcDecode(s, dict).first shouldBe "a "
    }

    @Test
    fun `detection finds two regions and ignores noise`() {
        val w = 40
        val h = 20
        val prob = FloatArray(w * h)
        fun fill(x0: Int, y0: Int, x1: Int, y1: Int, v: Float) {
            for (y in y0..y1) for (x in x0..x1) prob[y * w + x] = v
        }
        fill(2, 5, 12, 9, 0.9f)
        fill(25, 5, 35, 9, 0.9f)
        fill(20, 15, 20, 15, 0.9f) // single pixel noise
        val boxes = PaddleOcrMath.detectBoxes(prob, w, h)
        boxes.size shouldBe 2
        (boxes[0].left <= 2 && boxes[0].right >= 13) shouldBe true
    }

    @Test
    fun `detector keeps thin diagonal strokes connected and rejects isolated specks`() {
        val w = 16
        val h = 16
        val prob = FloatArray(w * h)
        for (i in 0 until 4) prob[(5 + i) * w + (5 + i)] = 0.9f
        prob[12 * w + 12] = 0.9f
        val boxes = PaddleOcrMath.detectBoxes(prob, w, h)
        boxes.size shouldBe 1
        boxes.single().width shouldBe 6
        boxes.single().height shouldBe 6
    }

    @Test
    fun `vertical text layout is detected even when vertical columns are a minority`() {
        val boxes = buildList {
            add(PaddleOcrMath.Box(10, 10, 30, 150))
            add(PaddleOcrMath.Box(50, 10, 70, 150))
            repeat(8) { index ->
                val x = 100 + index * 30
                add(PaddleOcrMath.Box(x, 10, x + 25, 24))
            }
        }
        PaddleOcrMath.shouldFallbackForVerticalText(boxes) shouldBe true
    }

    @Test
    fun `small vertical noise does not force the fallback`() {
        val boxes = buildList {
            add(PaddleOcrMath.Box(10, 10, 20, 25))
            repeat(9) { index ->
                val x = 40 + index * 30
                add(PaddleOcrMath.Box(x, 10, x + 25, 28))
            }
        }
        PaddleOcrMath.shouldFallbackForVerticalText(boxes) shouldBe false
    }

    @Test
    fun `model repository follows the language`() {
        PaddleOcrMath.recognitionRepo("ko") shouldBe "PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx"
        PaddleOcrMath.recognitionRepo("fr") shouldBe "PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx"
        PaddleOcrMath.recognitionRepo("auto") shouldBe PaddleOcrMath.DEFAULT_REC_REPO
        PaddleOcrMath.modelUrl("A/b", "abc", "x.onnx") shouldBe "https://huggingface.co/A/b/resolve/abc/x.onnx"
    }

    @Test
    fun `tightly stacked lines join only when balloon ownership is unknown`() {
        fun line(top: Int, text: String) = TextBlock(android.graphics.Rect(10, top, 110, top + 20), text)
        val lines = listOf(line(0, "one"), line(26, "two"), line(52, "three"))
        PaddleOcrMath.mergeLines(lines, joinStacked = true, sameSpeechRegion = { _, _ -> null }).size shouldBe 1
        PaddleOcrMath.mergeLines(lines, joinStacked = true, sameSpeechRegion = { _, _ -> false }).size shouldBe 3
    }

    @Test
    fun `stacked lines whose boxes overlap a little are one sentence, not one row`() {
        fun lines() = listOf(
            TextBlock(android.graphics.Rect(60, 6279, 204, 6298), "SHEN BAIIS THE"),
            TextBlock(android.graphics.Rect(38, 6288, 213, 6323), "REAL THREAT HERE"),
        )
        // Unknown ownership permits geometric fallback; an explicit different-balloon result does not.
        val unknown = PaddleOcrMath.mergeLines(lines(), joinStacked = true, sameSpeechRegion = { _, _ -> null })
        unknown.map { it.text } shouldBe listOf("SHEN BAIIS THE\nREAL THREAT HERE")
        val apart = PaddleOcrMath.mergeLines(lines(), joinStacked = true, sameSpeechRegion = { _, _ -> false })
        apart.size shouldBe 2
        val together = PaddleOcrMath.mergeLines(lines()) { _, _ -> true }
        together.map { it.text } shouldBe listOf("SHEN BAIIS THE\nREAL THREAT HERE")
        // fragments side by side on one baseline are still one row
        val row = listOf(
            TextBlock(android.graphics.Rect(10, 10, 48, 30), "Hello"),
            TextBlock(android.graphics.Rect(58, 14, 98, 36), "world"),
        )
        PaddleOcrMath.mergeLines(row).map { it.text } shouldBe listOf("Hello world")
    }

    @Test
    fun splitsTwoCloselyStackedLinesWhenTheDetectorComponentHasANarrowValley() {
        val hits = intArrayOf(100, 100, 100, 8, 100, 100, 100)
        val left = IntArray(hits.size) { 10 }
        val right = IntArray(hits.size) { 49 }
        val bands = PaddleOcrMath.splitRows(hits, left, right, 0, hits.lastIndex, minSize = 2)
        bands.size shouldBe 2
        bands[0][1] shouldBe 0
        bands[0][3] shouldBe 2
        bands[1][1] shouldBe 4
        bands[1][3] shouldBe 6
    }

    @Test
    fun aTinyLowConfidenceLineDoesNotDiscardTheReadableRestOfOneBubble() {
        val confidence = PaddleOcrMath.aggregateTextConfidence(
            listOf(
                "This is a readable sentence" to 0.92f,
                "I" to 0.20f,
            ),
        )
        (confidence!! > 0.88f) shouldBe true
    }

    @Test
    fun confidenceOfSeveralEquallyShortLinesRemainsTheirAverage() {
        PaddleOcrMath.aggregateTextConfidence(
            listOf("NO" to 0.60f, "YES" to 0.80f),
        ) shouldBe 0.72f
    }

    @Test
    fun unknownLineConfidenceDoesNotReplaceKnownScores() {
        PaddleOcrMath.aggregateTextConfidence(
            listOf("Readable" to 0.90f, "Unknown" to null),
        ) shouldBe 0.90f
    }
}
