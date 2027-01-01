package mini.pic

import java.io.File
import java.io.FileInputStream
import java.io.InputStream

internal const val EXIF_ORIENTATION_NORMAL = 1
private const val TAG_ORIENTATION = 0x0112
private const val MAX_HEADER_SCAN_BYTES = 2 * 1024 * 1024
private const val MAX_EXIF_PAYLOAD_BYTES = 512 * 1024

/** Minimal zero-dependency EXIF orientation reader for JPEG, PNG (eXIf), and WebP (EXIF). */
internal object ExifOrientation {
    fun read(filePath: String): Int = try {
        FileInputStream(File(filePath)).use { read(it) }
    } catch (_: Exception) {
        EXIF_ORIENTATION_NORMAL
    }

    fun read(input: InputStream): Int = try {
        val head = readFully(input, 12) ?: return EXIF_ORIENTATION_NORMAL
        when {
            head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> readJpeg(head, input)
            head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
                head[2] == 0x4E.toByte() && head[3] == 0x47.toByte() &&
                head[4] == 0x0D.toByte() && head[5] == 0x0A.toByte() &&
                head[6] == 0x1A.toByte() && head[7] == 0x0A.toByte() -> readPng(head, input)
            asciiEquals(head, 0, "RIFF") && asciiEquals(head, 8, "WEBP") -> readWebp(input)
            else -> EXIF_ORIENTATION_NORMAL
        }
    } catch (_: Exception) {
        EXIF_ORIENTATION_NORMAL
    }

    private fun readJpeg(head: ByteArray, input: InputStream): Int {
        // Feed already-read bytes [2..11] back before reading from the underlying stream.
        var pos = 2
        var consumed = 0
        fun nextByte(): Int {
            if (consumed++ >= MAX_HEADER_SCAN_BYTES) return -1
            return if (pos < head.size) head[pos++].toInt() and 0xFF else input.read()
        }
        fun nextBytes(count: Int): ByteArray? {
            if (count < 0 || count > MAX_EXIF_PAYLOAD_BYTES || consumed + count > MAX_HEADER_SCAN_BYTES) return null
            val out = ByteArray(count)
            var off = 0
            while (off < count && pos < head.size) {
                out[off++] = head[pos++]
                consumed++
            }
            while (off < count) {
                val n = input.read(out, off, count - off)
                if (n <= 0) return null
                off += n
                consumed += n
            }
            return out
        }
        fun skipBytes(count: Int): Boolean {
            if (count < 0 || consumed + count > MAX_HEADER_SCAN_BYTES) return false
            var left = count
            while (left > 0 && pos < head.size) {
                pos++
                consumed++
                left--
            }
            while (left > 0) {
                val skipped = input.skip(left.toLong())
                if (skipped > 0L) {
                    val step = skipped.toInt()
                    left -= step
                    consumed += step
                } else {
                    if (input.read() < 0) return false
                    left--
                    consumed++
                }
            }
            return true
        }

        while (true) {
            var b = nextByte()
            while (b != 0xFF) {
                if (b < 0) return EXIF_ORIENTATION_NORMAL
                b = nextByte()
            }
            while (b == 0xFF) b = nextByte()
            if (b < 0 || b == 0xDA || b == 0xD9) return EXIF_ORIENTATION_NORMAL
            // Standalone markers without payload length (RST0..RST7, SOI, TEM).
            if (b == 0x01 || b in 0xD0..0xD8) continue
            val lenHi = nextByte()
            val lenLo = nextByte()
            if (lenHi < 0 || lenLo < 0) return EXIF_ORIENTATION_NORMAL
            val segLen = ((lenHi shl 8) or lenLo) - 2
            if (segLen < 0) return EXIF_ORIENTATION_NORMAL
            if (b == 0xE1 && segLen >= 14 && segLen <= MAX_EXIF_PAYLOAD_BYTES) {
                val payload = nextBytes(segLen) ?: return EXIF_ORIENTATION_NORMAL
                if (isExifHeader(payload, 0)) {
                    val o = parseTiffOrientation(payload, 6, payload.size - 6)
                    if (o in 1..8) return o
                }
            } else if (!skipBytes(segLen)) {
                return EXIF_ORIENTATION_NORMAL
            }
        }
    }

    private fun readPng(head: ByteArray, input: InputStream): Int {
        // Already consumed 4 bytes of the first chunk length [8..11].
        var consumed = 0
        var firstLen = readBe32(head, 8)
        var first = true
        while (consumed < MAX_HEADER_SCAN_BYTES) {
            val len = if (first) {
                first = false
                firstLen
            } else {
                val lb = readFully(input, 4) ?: return EXIF_ORIENTATION_NORMAL
                consumed += 4
                readBe32(lb, 0)
            }
            if (len < 0) return EXIF_ORIENTATION_NORMAL
            val type = readFully(input, 4) ?: return EXIF_ORIENTATION_NORMAL
            consumed += 4
            if (asciiEquals(type, 0, "IEND") || asciiEquals(type, 0, "IDAT")) return EXIF_ORIENTATION_NORMAL
            if (asciiEquals(type, 0, "eXIf") && len in 8..MAX_EXIF_PAYLOAD_BYTES) {
                val payload = readFully(input, len) ?: return EXIF_ORIENTATION_NORMAL
                val offset = if (isExifHeader(payload, 0)) 6 else 0
                return parseTiffOrientation(payload, offset, payload.size - offset)
            }
            if (!skipFully(input, len.toLong() + 4L)) return EXIF_ORIENTATION_NORMAL
            consumed += len + 4
        }
        return EXIF_ORIENTATION_NORMAL
    }

    private fun readWebp(input: InputStream): Int {
        var consumed = 0
        while (consumed < MAX_HEADER_SCAN_BYTES) {
            val hdr = readFully(input, 8) ?: return EXIF_ORIENTATION_NORMAL
            consumed += 8
            val len = readLe32(hdr, 4)
            if (len < 0) return EXIF_ORIENTATION_NORMAL
            val padded = len.toLong() + (len and 1)
            if (asciiEquals(hdr, 0, "EXIF") && len in 8..MAX_EXIF_PAYLOAD_BYTES) {
                val payload = readFully(input, len) ?: return EXIF_ORIENTATION_NORMAL
                val offset = if (isExifHeader(payload, 0)) 6 else 0
                return parseTiffOrientation(payload, offset, payload.size - offset)
            }
            if (!skipFully(input, padded)) return EXIF_ORIENTATION_NORMAL
            consumed += padded.toInt()
        }
        return EXIF_ORIENTATION_NORMAL
    }

    internal fun parseTiffOrientation(data: ByteArray, start: Int, length: Int): Int {
        if (length < 8 || start < 0 || start + length > data.size) return EXIF_ORIENTATION_NORMAL
        val little = when {
            data[start] == 'I'.code.toByte() && data[start + 1] == 'I'.code.toByte() -> true
            data[start] == 'M'.code.toByte() && data[start + 1] == 'M'.code.toByte() -> false
            else -> return EXIF_ORIENTATION_NORMAL
        }
        fun u16(off: Int): Int = if (little) {
            (data[start + off].toInt() and 0xFF) or ((data[start + off + 1].toInt() and 0xFF) shl 8)
        } else {
            ((data[start + off].toInt() and 0xFF) shl 8) or (data[start + off + 1].toInt() and 0xFF)
        }
        fun u32(off: Int): Long = if (little) {
            (data[start + off].toLong() and 0xFF) or
                ((data[start + off + 1].toLong() and 0xFF) shl 8) or
                ((data[start + off + 2].toLong() and 0xFF) shl 16) or
                ((data[start + off + 3].toLong() and 0xFF) shl 24)
        } else {
            ((data[start + off].toLong() and 0xFF) shl 24) or
                ((data[start + off + 1].toLong() and 0xFF) shl 16) or
                ((data[start + off + 2].toLong() and 0xFF) shl 8) or
                (data[start + off + 3].toLong() and 0xFF)
        }
        if (u16(2) != 0x002A) return EXIF_ORIENTATION_NORMAL
        val ifdOffset = u32(4)
        if (ifdOffset < 8L || ifdOffset + 2L > length) return EXIF_ORIENTATION_NORMAL
        val ifd = ifdOffset.toInt()
        val count = u16(ifd)
        var entryOff = ifd + 2
        for (i in 0 until count) {
            if (entryOff + 12 > length) return EXIF_ORIENTATION_NORMAL
            val tag = u16(entryOff)
            if (tag == TAG_ORIENTATION) {
                val type = u16(entryOff + 2)
                val valueCount = u32(entryOff + 4)
                if (type == 3 && valueCount >= 1L) {
                    val value = u16(entryOff + 8)
                    return if (value in 1..8) value else EXIF_ORIENTATION_NORMAL
                }
                return EXIF_ORIENTATION_NORMAL
            }
            entryOff += 12
        }
        return EXIF_ORIENTATION_NORMAL
    }

    private fun isExifHeader(data: ByteArray, off: Int): Boolean =
        off + 6 <= data.size &&
            data[off] == 'E'.code.toByte() && data[off + 1] == 'x'.code.toByte() &&
            data[off + 2] == 'i'.code.toByte() && data[off + 3] == 'f'.code.toByte() &&
            data[off + 4] == 0.toByte() && data[off + 5] == 0.toByte()

    private fun asciiEquals(data: ByteArray, off: Int, text: String): Boolean {
        if (off + text.length > data.size) return false
        for (i in text.indices) {
            if (data[off + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun readBe32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readLe32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun readFully(input: InputStream, count: Int): ByteArray? {
        if (count < 0) return null
        val out = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = input.read(out, off, count - off)
            if (n <= 0) return null
            off += n
        }
        return out
    }

    private fun skipFully(input: InputStream, count: Long): Boolean {
        var left = count
        while (left > 0L) {
            val n = input.skip(left)
            if (n > 0L) {
                left -= n
            } else {
                if (input.read() < 0) return false
                left--
            }
        }
        return true
    }

    // Used by tests / callers that already have bytes in memory.
    internal fun readBytes(bytes: ByteArray): Int = read(bytes.inputStream())
}
