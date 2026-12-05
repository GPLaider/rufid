package io.github.rufid.download

import io.github.rufid.core.SeekableBlockDevice
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectDownloadWriterTest {

    private val payload = ByteArray(3 * 1024 * 1024 + 17) { (it % 251).toByte() }

    @Test
    fun writesDownloadWhenChecksumMatches() {
        val device = MemoryBlockDevice(payload.size.toLong().roundUp(512))
        val expected = sha256(payload)

        val written = DirectDownloadWriter(device).write(sourceUrl(), expected) {}

        assertEquals(payload.size.toLong(), written)
        assertEquals(expected, sha256(device.bytes.copyOf(payload.size)))
    }

    @Test
    fun rejectsDownloadWhenChecksumDiffers() {
        val device = MemoryBlockDevice(payload.size.toLong().roundUp(512))
        val wrong = "00".repeat(32)

        val error = assertThrows(IOException::class.java) {
            DirectDownloadWriter(device).write(sourceUrl(), wrong) {}
        }
        assertTrue(error.message!!.contains("SHA-256 mismatch"))
        assertTrue(error.message!!.contains(sha256(payload)))
    }

    @Test
    fun writesDownloadWithoutChecksum() {
        val device = MemoryBlockDevice(payload.size.toLong().roundUp(512))

        DirectDownloadWriter(device).write(sourceUrl(), null) {}

        assertEquals(sha256(payload), sha256(device.bytes.copyOf(payload.size)))
    }

    @Test
    fun normalizesChecksumInput() {
        val hex = "AB".repeat(32)
        assertEquals(hex.lowercase(), DirectDownloadWriter.normalizeSha256(" $hex "))
        assertEquals(null, DirectDownloadWriter.normalizeSha256(""))
        assertEquals(null, DirectDownloadWriter.normalizeSha256(null))
        assertThrows(IllegalArgumentException::class.java) {
            DirectDownloadWriter.normalizeSha256("not-a-checksum")
        }
    }

    private fun sourceUrl(): String {
        val file = File.createTempFile("rufid-download-test", ".img")
        file.deleteOnExit()
        file.writeBytes(payload)
        return file.toURI().toURL().toString()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun Long.roundUp(multiple: Long) = this + (multiple - this % multiple) % multiple

    private class MemoryBlockDevice(
        override val sizeBytes: Long,
        override val blockSize: Int = 512,
    ) : SeekableBlockDevice {
        val bytes = ByteArray(sizeBytes.toInt())
        private var position = 0

        override fun seek(byteOffset: Long) {
            position = byteOffset.toInt()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            bytes.copyInto(buffer, offset, position, position + length)
            position += length
            return length
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            buffer.copyInto(bytes, position, offset, offset + length)
            position += length
        }

        override fun flush() = Unit

        override fun close() = Unit
    }
}
