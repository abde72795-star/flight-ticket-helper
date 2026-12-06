package eu.kanade.tachiyomi.ui.reader.translate.font

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Font container detection and WOFF unpacking (WOFF is zlib-compressed TrueType/OpenType). */
object FontFormats {

    enum class Format(val extension: String) {
        TTF("ttf"),
        OTF("otf"),
        TTC("ttc"),
        WOFF("woff"),
        WOFF2("woff2"),
        UNKNOWN(""),
    }

    class InvalidFontException(message: String) : Exception(message)

    fun detect(head: ByteArray): Format {
        if (head.size < 4) return Format.UNKNOWN
        val tag = String(head, 0, 4, Charsets.ISO_8859_1)
        return when {
            tag == "OTTO" -> Format.OTF
            tag == "ttcf" -> Format.TTC
            tag == "wOFF" -> Format.WOFF
            tag == "wOF2" -> Format.WOFF2
            tag == "true" || (head[0] == 0.toByte() && head[1] == 1.toByte() && head[2] == 0.toByte() && head[3] == 0.toByte()) ->
                Format.TTF
            else -> Format.UNKNOWN
        }
    }

    /** Rebuilds a plain sfnt (TTF/OTF) file from a WOFF 1.0 file so Android can load it. */
    fun woffToSfnt(data: ByteArray): ByteArray {
        if (data.size < WOFF_HEADER) throw InvalidFontException("The WOFF file is truncated")
        val input = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val flavor = input.getInt(4)
        val numTables = input.getShort(12).toInt() and 0xFFFF
        if (numTables == 0 || data.size < WOFF_HEADER + numTables * WOFF_ENTRY) {
            throw InvalidFontException("The WOFF table directory is damaged")
        }

        class Table(val tag: Int, val checksum: Int, val data: ByteArray)

        val tables = (0 until numTables).map { i ->
            val e = WOFF_HEADER + i * WOFF_ENTRY
            val tag = input.getInt(e)
            val offset = input.getInt(e + 4)
            val compLength = input.getInt(e + 8)
            val origLength = input.getInt(e + 12)
            val checksum = input.getInt(e + 16)
            if (offset < 0 || compLength < 0 || origLength < 0 || offset.toLong() + compLength > data.size) {
                throw InvalidFontException("A WOFF table points outside the file")
            }
            val raw = data.copyOfRange(offset, offset + compLength)
            val table = if (compLength < origLength) inflate(raw, origLength) else raw
            Table(tag, checksum, table)
        }.sortedBy { it.tag.toLong() and 0xFFFFFFFFL }

        var pow = 1
        var log = 0
        while (pow * 2 <= numTables) {
            pow *= 2
            log++
        }
        val searchRange = pow * 16
        val headerSize = 12 + numTables * 16
        var total = headerSize
        tables.forEach { total += align4(it.data.size) }

        val out = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        out.putInt(flavor)
        out.putShort(numTables.toShort())
        out.putShort(searchRange.toShort())
        out.putShort(log.toShort())
        out.putShort((numTables * 16 - searchRange).toShort())
        var offset = headerSize
        tables.forEach {
            out.putInt(it.tag)
            out.putInt(it.checksum)
            out.putInt(offset)
            out.putInt(it.data.size)
            offset += align4(it.data.size)
        }
        tables.forEach {
            out.put(it.data)
            repeat(align4(it.data.size) - it.data.size) { out.put(0) }
        }
        return out.array()
    }

    private fun inflate(raw: ByteArray, expected: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(raw)
            val result = ByteArray(expected)
            var read = 0
            while (read < expected && !inflater.finished()) {
                val n = inflater.inflate(result, read, expected - read)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                read += n
            }
            if (read != expected) throw InvalidFontException("A WOFF table could not be decompressed")
            return result
        } catch (e: DataFormatException) {
            throw InvalidFontException("A WOFF table is corrupted")
        } finally {
            inflater.end()
        }
    }

    private fun align4(n: Int) = (n + 3) and 3.inv()

    private const val WOFF_HEADER = 44
    private const val WOFF_ENTRY = 20
}
