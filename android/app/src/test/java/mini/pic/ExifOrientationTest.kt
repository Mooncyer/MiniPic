package mini.pic

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class ExifOrientationTest {
    private fun tiff(orientation: Int, littleEndian: Boolean, tagCount: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            if (littleEndian) {
                out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
            } else {
                out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
            }
        }
        fun u32(v: Int) {
            if (littleEndian) {
                out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
                out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF)
            } else {
                out.write((v ushr 24) and 0xFF); out.write((v ushr 16) and 0xFF)
                out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
            }
        }
        out.write((if (littleEndian) "II" else "MM").toByteArray())
        u16(0x002A)
        u32(8)
        u16(tagCount)
        if (tagCount >= 2) {
            // Dummy tag 0x0100 before orientation.
            u16(0x0100); u16(4); u32(1); u32(128)
        }
        if (tagCount >= 1) {
            u16(0x0112); u16(3); u32(1)
            u16(orientation); u16(0)
        }
        u32(0)
        return out.toByteArray()
    }

    private fun jpeg(exifPayload: ByteArray, extraApp0: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (extraApp0) {
            out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x06, 0x4A, 0x46, 0x49, 0x46))
        }
        val body = "Exif\u0000\u0000".toByteArray() + exifPayload
        val len = body.size + 2
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((len ushr 8) and 0xFF).toByte(), (len and 0xFF).toByte()))
        out.write(body)
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02))
        return out.toByteArray()
    }

    private fun png(exifPayload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun be32(v: Int) {
            out.write((v ushr 24) and 0xFF); out.write((v ushr 16) and 0xFF)
            out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
        }
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        be32(exifPayload.size)
        out.write("eXIf".toByteArray())
        out.write(exifPayload)
        be32(0) // CRC skipped by reader
        be32(0)
        out.write("IEND".toByteArray())
        be32(0)
        return out.toByteArray()
    }

    private fun webp(exifPayload: ByteArray, withPrefix: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        fun le32(v: Int) {
            out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF)
        }
        val chunk = if (withPrefix) "Exif\u0000\u0000".toByteArray() + exifPayload else exifPayload
        out.write("RIFF".toByteArray())
        le32(12 + chunk.size + (chunk.size and 1))
        out.write("WEBP".toByteArray())
        out.write("EXIF".toByteArray())
        le32(chunk.size)
        out.write(chunk)
        if ((chunk.size and 1) == 1) out.write(0)
        return out.toByteArray()
    }

    @Test fun jpegLittleAndBigEndianAndPrecedingSegments() {
        assertEquals(6, ExifOrientation.readBytes(jpeg(tiff(6, littleEndian = true))))
        assertEquals(8, ExifOrientation.readBytes(jpeg(tiff(8, littleEndian = false, tagCount = 2), extraApp0 = true)))
        assertEquals(3, ExifOrientation.readBytes(jpeg(tiff(3, littleEndian = true, tagCount = 2))))
    }

    @Test fun pngAndWebpFormats() {
        assertEquals(5, ExifOrientation.readBytes(png(tiff(5, littleEndian = false))))
        assertEquals(7, ExifOrientation.readBytes(webp(tiff(7, littleEndian = true), withPrefix = false)))
        assertEquals(4, ExifOrientation.readBytes(webp(tiff(4, littleEndian = false), withPrefix = true)))
    }

    @Test fun invalidOrMissingExifFallsBackToNormal() {
        assertEquals(EXIF_ORIENTATION_NORMAL, ExifOrientation.readBytes(byteArrayOf()))
        assertEquals(EXIF_ORIENTATION_NORMAL, ExifOrientation.readBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertEquals(EXIF_ORIENTATION_NORMAL, ExifOrientation.readBytes(jpeg(tiff(99, littleEndian = true))))
        assertEquals(EXIF_ORIENTATION_NORMAL, ExifOrientation.readBytes("GIF89a......".toByteArray()))
    }

    @Test fun fileOverloadReadsOrientationAndHandlesMissingFile() {
        val tmp = Files.createTempFile("exif-test-", ".jpg").toFile()
        try {
            tmp.writeBytes(jpeg(tiff(6, littleEndian = true)))
            assertEquals(6, ExifOrientation.read(tmp.path))
            assertEquals(EXIF_ORIENTATION_NORMAL, ExifOrientation.read(File(tmp.parentFile, "missing.jpg").path))
        } finally {
            tmp.delete()
        }
    }
}
