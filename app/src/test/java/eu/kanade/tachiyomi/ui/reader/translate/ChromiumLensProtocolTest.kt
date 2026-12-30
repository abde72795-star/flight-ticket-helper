package eu.kanade.tachiyomi.ui.reader.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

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
        val error = message(1 to varint(1))
        val response = message(1 to error)

        val thrown = runCatching {
            ChromiumLensProtocol.parseResponse(response, 800, 1200)
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertTrue(thrown?.message.orEmpty().contains("server error type 1"))
    }

    @Test
    fun `parses paragraph text word separators vertical direction and rotated geometry`() {
        val geometry = geometry(0.5f, 0.5f, 0.4f, 0.2f, 0.1f)
        val firstWord = message(
            2 to string("こんにちは"),
            3 to string(" "),
            4 to geometry(0.5f, 0.5f, 0.12f, 0.06f, 0.1f),
        )
        val secondWord = message(
            2 to string("世界"),
            3 to string(""),
            4 to geometry(0.55f, 0.5f, 0.08f, 0.06f, 0.1f),
        )
        val line = message(
            1 to firstWord,
            1 to secondWord,
            2 to geometry,
        )
        val paragraph = message(
            2 to line,
            3 to geometry,
            4 to varint(2),
        )
        val layout = message(1 to paragraph)
        val text = message(1 to layout)
        val objects = message(3 to text)
        val response = message(2 to objects)

        val blocks = ChromiumLensProtocol.parseResponse(response, 1000, 1000)

        assertEquals(1, blocks.size)
        assertEquals("こんにちは 世界", blocks.single().text)
        assertTrue(blocks.single().verticalSource)
        assertTrue(blocks.single().angle > 0f)
        assertEquals(8, blocks.single().corners.size)
        assertTrue(blocks.single().box.width() > 0 && blocks.single().box.height() > 0)
        assertEquals(listOf("こんにちは", "世界"), blocks.single().wordBoxes.map { it.text })
        assertEquals(2, blocks.single().wordBoxes.size)
        assertTrue(blocks.single().wordBoxes.all { it.box.width() > 0 && it.box.height() > 0 })
        val moved = blocks.single().offsetBy(12, 18)
        assertEquals(blocks.single().wordBoxes.first().box.left + 12, moved.wordBoxes.first().box.left)
        assertEquals(blocks.single().wordBoxes.first().box.top + 18, moved.wordBoxes.first().box.top)
        assertEquals(0, blocks.single().readingOrder)
    }

    private fun geometry(cx: Float, cy: Float, width: Float, height: Float, radians: Float): ByteArray {
        val rotated = message(
            1 to fixed32(cx),
            2 to fixed32(cy),
            3 to fixed32(width),
            4 to fixed32(height),
            5 to fixed32(radians),
            6 to varint(1),
        )
        return message(1 to rotated)
    }

    private fun message(vararg fields: Pair<Int, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        fields.forEach { (number, data) ->
            writeVarint(output, ((number shl 3) or 2).toLong())
            writeVarint(output, data.size.toLong())
            output.write(data)
        }
        return output.toByteArray()
    }

    private fun string(value: String): ByteArray = value.toByteArray(Charsets.UTF_8)

    private fun fixed32(value: Float): ByteArray {
        val bits = value.toBits()
        return byteArrayOf(
            (bits and 0xFF).toByte(),
            ((bits ushr 8) and 0xFF).toByte(),
            ((bits ushr 16) and 0xFF).toByte(),
            ((bits ushr 24) and 0xFF).toByte(),
        )
    }

    private fun varint(value: Int): ByteArray {
        val output = ByteArrayOutputStream()
        writeVarint(output, value.toLong())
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
                    0 -> offset = readVarint(bytes, offset).second
                    1 -> offset += 8
                    2 -> {
                        val (length, afterLength) = readVarint(bytes, offset)
                        offset = afterLength + length.toInt()
                    }
                    5 -> offset += 4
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
                val number = (tag.toInt() ushr 3)
                val wire = tag.toInt() and 7
                when (wire) {
                    0 -> {
                        val (_, afterValue) = readVarint(bytes, offset)
                        offset = afterValue
                        result += number to byteArrayOf()
                    }
                    2 -> {
                        val (length, afterLength) = readVarint(bytes, offset)
                        offset = afterLength
                        val end = offset + length.toInt()
                        require(end <= bytes.size)
                        result += number to bytes.copyOfRange(offset, end)
                        offset = end
                    }
                    else -> error("Unexpected wire type $wire in test fixture")
                }
            }
            return result
        }

        private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
            var result = 0L
            var shift = 0
            var index = start
            while (shift < 64) {
                val value = bytes[index++].toInt() and 0xFF
                result = result or ((value and 0x7F).toLong() shl shift)
                if (value and 0x80 == 0) return result to index
                shift += 7
            }
            error("Invalid varint")
        }
    }
}
