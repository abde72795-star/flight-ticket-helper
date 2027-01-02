package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.robolectric.annotation.Config
import org.robolectric.junit.jupiter.RobolectricExtension
import java.io.ByteArrayOutputStream

@ExtendWith(RobolectricExtension::class)
@Config(sdk = [34], application = android.app.Application::class)
class ChromiumLensProtocolTest {
    @Test
    fun `builds Chromium objects request with original image and locale metadata`() {
        val image = byteArrayOf(1, 2, 3, 4)
        val request = ChromiumLensProtocol.buildRequest(image, 800, 1200, "ja")

        val root = ProtoReader(request).fields()
        val objects = ProtoReader(root.single { it.first == 1 }.second).fields()
        val requestContext = ProtoReader(objects.single { it.first == 1 }.second).fields()
        val requestIdBytes = requestContext.single { it.first == 3 }.second
        val requestIdWireTypes = ProtoReader(requestIdBytes).wireTypes()
        assertEquals(0, requestIdWireTypes[1]) // uint64 uuid is a varint, not fixed64
        assertEquals(0, requestIdWireTypes[7]) // uint64 time_usec is a varint, not fixed64
        val context = ProtoReader(requestContext.single { it.first == 4 }.second).fields()
        val locale = ProtoReader(context.single { it.first == 4 }.second).fields()
        val imageData = ProtoReader(objects.single { it.first == 3 }.second).fields()
        val payload = ProtoReader(imageData.single { it.first == 1 }.second).fields()

        assertEquals("ja", locale.single { it.first == 1 }.second.toString(Charsets.UTF_8))
        assertEquals("DZ", locale.single { it.first == 2 }.second.toString(Charsets.UTF_8))
        assertEquals(image.toList(), payload.single { it.first == 1 }.second.toList())
    }

    @Test
    fun `surfaces a nonzero Lens server error instead of treating it as a blank page`() {
        // LensOverlayServerResponse.error is a message; error_type inside it is enum/varint.
        val error = message(varintField(1, 1))
        val response = message(messageField(1, error))

        val thrown = runCatching {
            ChromiumLensProtocol.parseResponse(response, 800, 1200)
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertTrue(thrown?.message.orEmpty().contains("server error type 1"))
    }

    @Test
    fun `parses paragraph text word separators vertical direction and rotated geometry`() {
        val paragraphGeometry = geometry(0.5f, 0.5f, 0.4f, 0.2f, 0.1f)
        val firstWord = message(
            stringField(2, "こんにちは"),
            stringField(3, " "),
            messageField(4, geometry(0.5f, 0.5f, 0.12f, 0.06f, 0.1f)),
        )
        val secondWord = message(
            stringField(2, "世界"),
            stringField(3, ""),
            messageField(4, geometry(0.55f, 0.5f, 0.08f, 0.06f, 0.1f)),
        )
        val line = message(
            messageField(1, firstWord),
            messageField(1, secondWord),
            messageField(2, paragraphGeometry),
        )
        val paragraph = message(
            messageField(2, line),
            messageField(3, paragraphGeometry),
            varintField(4, 2),
        )
        val layout = message(messageField(1, paragraph))
        val text = message(messageField(1, layout))
        val objects = message(messageField(3, text))
        val response = message(messageField(2, objects))

        val blocks = ChromiumLensProtocol.parseResponse(response, 1000, 1000)

        assertEquals(1, blocks.size)
        assertEquals("こんにちは 世界", blocks.single().text)
        assertTrue(blocks.single().verticalSource)
        assertTrue(blocks.single().angle > 0f)
        assertEquals(8, blocks.single().corners.size)
        val paragraphX = blocks.single().corners.filterIndexed { index, _ -> index % 2 == 0 }
        val paragraphY = blocks.single().corners.filterIndexed { index, _ -> index % 2 == 1 }
        assertTrue((paragraphX.maxOrNull() ?: 0f) > (paragraphX.minOrNull() ?: 0f))
        assertTrue((paragraphY.maxOrNull() ?: 0f) > (paragraphY.minOrNull() ?: 0f))
        assertEquals(listOf("こんにちは", "世界"), blocks.single().wordBoxes.map { it.text })
        assertEquals(2, blocks.single().wordBoxes.size)
        assertTrue(blocks.single().wordBoxes.all { it.corners.size == 8 })
        val originalWordCorners = blocks.single().wordBoxes.first().corners
        val moved = blocks.single().offsetBy(12, 18)
        val movedWordCorners = moved.wordBoxes.first().corners
        assertEquals(originalWordCorners[0] + 12f, movedWordCorners[0], 0.001f)
        assertEquals(originalWordCorners[1] + 18f, movedWordCorners[1], 0.001f)
        assertEquals(blocks.single().corners[0] + 12f, moved.corners[0], 0.001f)
        assertEquals(blocks.single().corners[1] + 18f, moved.corners[1], 0.001f)
        assertEquals(0, blocks.single().readingOrder)
    }

    @Test
    fun `strips aligned ellipsis dots on light bubbles while keeping strokes and lone dots intact`() {
        val w = 200
        val h = 100
        val paper = 0xFFB0B8BC.toInt()
        val ink = 0xFF101010.toInt()
        val pixels = IntArray(w * h) { paper }
        // A tall glyph stroke on the left
        for (y in 25..65) for (x in 20..32) pixels[y * w + x] = ink
        // Six aligned ellipsis dots on the right
        for (k in 0 until 6) {
            val dx = 60 + k * 14
            for (y in 44..49) for (x in dx..dx + 5) pixels[y * w + x] = ink
        }
        // One unrelated lone dot far below
        for (y in 80..85) for (x in 150..155) pixels[y * w + x] = ink

        val cleaned = ChromiumLensEllipsisRetry.stripAlignedEllipses(pixels, w, h)

        assertEquals(6, cleaned.dots.size)
        assertEquals(ink, cleaned.pixels[45 * w + 25]) // glyph stroke preserved
        assertEquals(paper, cleaned.pixels[46 * w + 62]) // ellipsis dot erased
        assertEquals(ink, cleaned.pixels[82 * w + 152]) // lone dot preserved
        val expanded = ChromiumLensEllipsisRetry.expandForDots(intArrayOf(20, 25, 38, 65), cleaned.dots)
        assertTrue(expanded[2] >= 134)
    }

    @Test
    fun `strips aligned white ellipsis dots on dark bubbles without touching light strokes`() {
        val w = 200
        val h = 100
        val dark = 0xFF060608.toInt()
        val white = 0xFFF2F2F2.toInt()
        val pixels = IntArray(w * h) { dark }
        for (y in 25..65) for (x in 20..32) pixels[y * w + x] = white
        for (k in 0 until 6) {
            val dx = 60 + k * 14
            for (y in 44..49) for (x in dx..dx + 5) pixels[y * w + x] = white
        }

        val cleaned = ChromiumLensEllipsisRetry.stripAlignedEllipses(pixels, w, h)

        assertEquals(6, cleaned.dots.size)
        assertEquals(white, cleaned.pixels[45 * w + 25]) // bright glyph stroke preserved
        assertEquals(dark, cleaned.pixels[46 * w + 62]) // white ellipsis dot erased on dark bubble
    }

    @Test
    fun `preserves true pixel-space tilt angle on tall webtoon aspect ratios`() {
        val radians = -0.295f // ~ -16.9° (real SQUELCH slope)
        val geometry = geometry(0.5f, 0.5f, 0.4f, 0.08f, radians)
        val word = message(
            stringField(2, "SQUELCH"),
            stringField(3, ""),
            messageField(4, geometry),
        )
        val line = message(messageField(1, word), messageField(2, geometry))
        val paragraph = message(messageField(2, line), messageField(3, geometry))
        val response = message(messageField(2, message(messageField(3, message(messageField(1, message(messageField(1, paragraph))))))))

        val block = ChromiumLensProtocol.parseResponse(response, 900, 2000).single()

        // Must stay ~ -16.9°, NOT inflated by H/W = 2.22 to ~ -34°!
        assertEquals(-16.9f, block.angle, 0.5f)
        // Top edge angle of corners must match block.angle without aspect-ratio shear.
        assertEquals(-16.9f, TextGeometry.angleOf(block.corners), 0.5f)
    }

    @Test
    fun `mergeRecovered keeps real text replaces punctuation hits and expands over dots`() {
        val existing = TextBlock(android.graphics.Rect(10, 200, 180, 260), "هل يمكنك؟")
        val junkDots = TextBlock(android.graphics.Rect(100, 40, 160, 70), "...")
        val recovered = TextBlock(android.graphics.Rect(30, 30, 90, 75), "我说")
        val duplicate = TextBlock(android.graphics.Rect(12, 202, 178, 258), "هل يمكنك")
        val dots = listOf(ChromiumLensEllipsisRetry.Dot(100, 48, 110, 58), ChromiumLensEllipsisRetry.Dot(116, 48, 126, 58))

        val merged = ChromiumLensEllipsisRetry.mergeRecovered(
            primary = listOf(existing, junkDots),
            secondary = listOf(recovered, duplicate),
            dots = dots,
            width = 300,
            height = 300,
        )

        assertEquals(listOf("هل يمكنك؟", "我说"), merged.map { it.text })
        assertEquals(126, merged.last().box.right)
    }

    @Test
    fun `strips JPEG-compressed gray-white ellipsis dots on dark bubbles`() {
        val w = 200
        val h = 100
        val dark = 0xFF050507.toInt()
        val dimWhite = 0xFF909094.toInt() // luma ~144, simulates glowing/compressed `……`
        val pixels = IntArray(w * h) { dark }
        for (y in 25..65) for (x in 20..32) pixels[y * w + x] = dimWhite
        for (k in 0 until 6) {
            val dx = 60 + k * 14
            for (y in 44..48) for (x in dx..dx + 4) pixels[y * w + x] = dimWhite
        }

        val cleaned = ChromiumLensEllipsisRetry.stripAlignedEllipses(pixels, w, h)

        assertEquals(6, cleaned.dots.size)
        assertEquals(dark, cleaned.pixels[46 * w + 62])
        assertEquals(dimWhite, cleaned.pixels[45 * w + 25])
    }

    @Test
    fun `mergeRecovered upgrades truncated primary line to full multi-line paragraph`() {
        val truncated = TextBlock(android.graphics.Rect(40, 40, 220, 90), "这声音也是")
        val fullParagraph = TextBlock(android.graphics.Rect(38, 38, 225, 145), "这声音也是\n假的……")

        val merged = ChromiumLensEllipsisRetry.mergeRecovered(
            primary = listOf(truncated),
            secondary = listOf(fullParagraph),
            dots = emptyList(),
            width = 300,
            height = 300,
        )

        assertEquals(listOf("这声音也是\n假的……"), merged.map { it.text })
    }

    private data class WireField(
        val number: Int,
        val wireType: Int,
        val bytes: ByteArray,
    )

    private fun stringField(number: Int, value: String): WireField =
        WireField(number, WIRE_LENGTH_DELIMITED, value.toByteArray(Charsets.UTF_8))

    private fun messageField(number: Int, value: ByteArray): WireField =
        WireField(number, WIRE_LENGTH_DELIMITED, value)

    private fun varintField(number: Int, value: Int): WireField =
        WireField(number, WIRE_VARINT, encodeVarint(value.toLong()))

    private fun fixed32Field(number: Int, value: Float): WireField {
        val bits = value.toBits()
        return WireField(
            number,
            WIRE_FIXED32,
            byteArrayOf(
                (bits and 0xFF).toByte(),
                ((bits ushr 8) and 0xFF).toByte(),
                ((bits ushr 16) and 0xFF).toByte(),
                ((bits ushr 24) and 0xFF).toByte(),
            ),
        )
    }

    private fun geometry(cx: Float, cy: Float, width: Float, height: Float, radians: Float): ByteArray {
        // Geometry.bounding_box is field 1; CenterRotatedBox then stores six scalar fields directly.
        val centerRotatedBox = message(
            fixed32Field(1, cx),
            fixed32Field(2, cy),
            fixed32Field(3, width),
            fixed32Field(4, height),
            fixed32Field(5, radians),
            varintField(6, 1), // NORMALIZED coordinate type
        )
        return message(messageField(1, centerRotatedBox))
    }

    private fun message(vararg fields: WireField): ByteArray {
        val output = ByteArrayOutputStream()
        fields.forEach { field ->
            writeVarint(output, ((field.number shl 3) or field.wireType).toLong())
            when (field.wireType) {
                WIRE_VARINT -> output.write(field.bytes)
                WIRE_LENGTH_DELIMITED -> {
                    writeVarint(output, field.bytes.size.toLong())
                    output.write(field.bytes)
                }
                WIRE_FIXED32 -> {
                    require(field.bytes.size == 4)
                    output.write(field.bytes)
                }
                else -> error("Unsupported test wire type ${field.wireType}")
            }
        }
        return output.toByteArray()
    }

    private fun encodeVarint(value: Long): ByteArray {
        val output = ByteArrayOutputStream()
        writeVarint(output, value)
        return output.toByteArray()
    }

    private fun writeVarint(output: ByteArrayOutputStream, value: Long) {
        var remaining = value
        while ((remaining and -128L) != 0L) {
            output.write(((remaining and 0x7FL) or 0x80L).toInt())
            remaining = remaining ushr 7
        }
        output.write(remaining.toInt())
    }

    private class ProtoReader(private val bytes: ByteArray) {
        fun wireTypes(): Map<Int, Int> {
            val result = linkedMapOf<Int, Int>()
            var offset = 0
            while (offset < bytes.size) {
                val (tag, afterTag) = readVarint(bytes, offset)
                offset = afterTag
                val number = tag.toInt() ushr 3
                val wire = tag.toInt() and 7
                result[number] = wire
                when (wire) {
                    WIRE_VARINT -> offset = readVarint(bytes, offset).second
                    WIRE_FIXED64 -> offset += 8
                    WIRE_LENGTH_DELIMITED -> {
                        val (length, afterLength) = readVarint(bytes, offset)
                        offset = afterLength + length.toInt()
                    }
                    WIRE_FIXED32 -> offset += 4
                    else -> error("Unsupported wire type $wire in test fixture")
                }
                require(offset <= bytes.size)
            }
            return result
        }

        fun fields(): List<Pair<Int, ByteArray>> {
            val result = mutableListOf<Pair<Int, ByteArray>>()
            var offset = 0
            while (offset < bytes.size) {
                val (tag, afterTag) = readVarint(bytes, offset)
                offset = afterTag
                val number = tag.toInt() ushr 3
                val wire = tag.toInt() and 7
                when (wire) {
                    WIRE_VARINT -> {
                        val (_, afterValue) = readVarint(bytes, offset)
                        offset = afterValue
                        result += number to byteArrayOf()
                    }
                    WIRE_LENGTH_DELIMITED -> {
                        val (length, afterLength) = readVarint(bytes, offset)
                        offset = afterLength
                        val end = offset + length.toInt()
                        require(end <= bytes.size)
                        result += number to bytes.copyOfRange(offset, end)
                        offset = end
                    }
                    else -> error("Unexpected wire type $wire in request fixture")
                }
            }
            return result
        }

        private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
            var result = 0L
            var shift = 0
            var index = start
            while (shift < 64) {
                require(index < bytes.size) { "Truncated test varint" }
                val value = bytes[index++].toInt() and 0xFF
                result = result or ((value and 0x7F).toLong() shl shift)
                if (value and 0x80 == 0) return result to index
                shift += 7
            }
            error("Invalid varint")
        }
    }

    private companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LENGTH_DELIMITED = 2
        const val WIRE_FIXED32 = 5
    }
}
