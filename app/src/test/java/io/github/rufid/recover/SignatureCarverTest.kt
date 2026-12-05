package io.github.rufid.recover

import io.github.rufid.core.SeekableBlockDevice
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SignatureCarverTest {

    @Test
    fun carvesPngJpegPdfZipAndWavFromRawImage() {
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x01, 0x02, 0x03, 0x04,
            0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
        val jpg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x11, 0x22,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val pdf = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF".toByteArray()
        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry("hello.txt"))
            zos.write("zip-carve-content".toByteArray())
            zos.closeEntry()
        }
        val zip = zipOut.toByteArray()

        val wav = ByteArray(64).also { w ->
            "RIFF".toByteArray().copyInto(w, 0)
            ByteBuffer.wrap(w, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(64 - 8)
            "WAVE".toByteArray().copyInto(w, 8)
            w[63] = 0x77
        }

        val disk = MemDevice(1024 * 1024)
        png.copyInto(disk.bytes, 4 * 512)
        jpg.copyInto(disk.bytes, 10 * 512)
        pdf.copyInto(disk.bytes, 20 * 512)
        zip.copyInto(disk.bytes, 30 * 512)
        wav.copyInto(disk.bytes, 40 * 512)

        val carver = SignatureCarver(disk)
        val found = carver.scan()
        assertEquals(listOf("png", "jpg", "pdf", "zip", "wav"), found.map { it.extension })

        val expected = listOf(png, jpg, pdf, zip, wav)
        found.zip(expected).forEach { (cand, want) ->
            val out = ByteArrayOutputStream()
            carver.extract(cand, out)
            assertArrayEquals("Mismatch for ${cand.extension}", want, out.toByteArray())
        }
    }

    private class MemDevice(override val sizeBytes: Long) : SeekableBlockDevice {
        override val blockSize: Int = 512
        val bytes = ByteArray(sizeBytes.toInt())
        private var pos = 0

        override fun seek(byteOffset: Long) { pos = byteOffset.toInt() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            bytes.copyInto(buffer, offset, pos, pos + length)
            pos += length
            return length
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            buffer.copyInto(bytes, pos, offset, offset + length)
            pos += length
        }
        override fun flush() = Unit
        override fun close() = Unit
    }
}
