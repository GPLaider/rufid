package io.github.rufid.download

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.OperationCancelledException
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectDownloadWriterTest {

    private val payload = ByteArray(3 * 1024 * 1024 + 17) { (it % 251).toByte() }

    @Test
    fun writesDownloadWhenChecksumMatches() {
        val device = MemoryBlockDevice(payload.size.toLong().roundUp(512))
        val expected = sha256(payload)
        val phases = mutableListOf<Progress.Phase>()

        val written = DirectDownloadWriter(device).write(sourceUrl(), expected) { phases.add(it.phase) }

        assertEquals(payload.size.toLong(), written)
        assertEquals(expected, sha256(device.bytes.copyOf(payload.size)))
        assertEquals(Progress.Phase.Finished, phases.last())
    }

    @Test
    fun rejectsDownloadWhenChecksumDiffers() {
        val device = MemoryBlockDevice(payload.size.toLong().roundUp(512))
        val wrong = "00".repeat(32)
        val phases = mutableListOf<Progress.Phase>()

        val error = assertThrows(IOException::class.java) {
            DirectDownloadWriter(device).write(sourceUrl(), wrong) { phases.add(it.phase) }
        }
        assertTrue(error.message!!.contains("SHA-256 mismatch"))
        assertTrue(error.message!!.contains("expected=$wrong"))
        assertTrue(error.message!!.contains("actual=${sha256(payload)}"))
        assertFalse(phases.contains(Progress.Phase.Finished))
    }

    @Test
    fun writesDownloadWithoutChecksum() {
        val device = MemoryBlockDevice(payload.size.toLong().roundUp(512))

        DirectDownloadWriter(device).write(sourceUrl(), null) {}

        assertEquals(sha256(payload), sha256(device.bytes.copyOf(payload.size)))
    }

    @Test
    fun writesShortBinaryAndKeepsEveryByte() {
        val shortPayload = byteArrayOf(0x00, 0x01, 0x20, 0x3C, 0x21, 0xFF.toByte())
        val device = MemoryBlockDevice(512)
        val source = tempFile(".iso", shortPayload)

        val written = DirectDownloadWriter(device).write(source, sha256(shortPayload)) {}

        assertEquals(shortPayload.size.toLong(), written)
        assertArrayEquals(shortPayload, device.bytes.copyOf(shortPayload.size))
    }

    @Test
    fun rejectsHtmlPageByExtensionWithoutTouchingDevice() {
        val html = "<!doctype html><html><body>Download page</body></html>".toByteArray()
        val device = MemoryBlockDevice(4096)
        device.fill(0x42)
        val source = tempFile(".html", html)

        val error = assertThrows(HtmlLandingPageException::class.java) {
            DirectDownloadWriter(device).write(source, null) {}
        }
        assertTrue(error is IOException)
        assertTrue(error.message!!.contains("HTML"))
        assertDeviceUntouched(device)
    }

    @Test
    fun rejectsMislabeledHtmlInIsoWithoutTouchingDevice() {
        val html = "\uFEFF  \r\n <HTML lang=\"en\"><body>Mirror page</body></html>".toByteArray()
        val device = MemoryBlockDevice(4096)
        device.fill(0x42)
        val source = tempFile(".iso", html)

        val error = assertThrows(HtmlLandingPageException::class.java) {
            DirectDownloadWriter(device).write(source, null) {}
        }
        assertTrue(error.message!!.contains("HTML"))
        assertDeviceUntouched(device)
    }

    @Test
    fun rejectsHtmlContentTypesWithOptionalCharset() {
        assertTrue(DirectDownloadWriter.isHtmlContentType("text/html"))
        assertTrue(DirectDownloadWriter.isHtmlContentType("TEXT/HTML; charset=UTF-8"))
        assertTrue(DirectDownloadWriter.isHtmlContentType(" application/xhtml+xml ; charset=utf-8"))
        assertFalse(DirectDownloadWriter.isHtmlContentType("application/octet-stream"))
        assertFalse(DirectDownloadWriter.isHtmlContentType(null))
    }

    @Test
    fun detectsHtmlOnlyForObviousHeaders() {
        assertTrue(DirectDownloadWriter.looksLikeHtml("<!doctype html>".toByteArray()))
        assertTrue(DirectDownloadWriter.looksLikeHtml("\uFEFF \n<HTML>".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml("binary\u0000<ht".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml(ByteArray(0)))
        assertFalse(DirectDownloadWriter.looksLikeHtml("<htmlx>".toByteArray()))
    }

    @Test
    fun detectsOnlyClosedCommentPrefixedHtmlTags() {
        assertTrue(DirectDownloadWriter.looksLikeHtml("<!-- note --><html>".toByteArray()))
        assertTrue(DirectDownloadWriter.looksLikeHtml("\uFEFF \t<!-- a --><!-- b -->\r\n<!doctype html>".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml("<!-- <html> -->".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml("<!-- note -->".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml("<!-- unclosed <html>".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml("<!-- note -->binary<ht".toByteArray()))
        assertFalse(DirectDownloadWriter.looksLikeHtml("<!-- \u0000\u0001 -->".toByteArray()))
        val truncated = ("<!--" + "a".repeat(600) + "--><html>").toByteArray().copyOf(512)
        assertFalse(DirectDownloadWriter.looksLikeHtml(truncated))
    }

    @Test
    fun cancellationAfterShortPrefixChunkPreventsSecondRead() {
        val token = CancellationToken.active()
        var reads = 0
        var resets = 0
        val stream = object : InputStream() {
            override fun read(): Int = throw IOException("unexpected single-byte read")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reads++
                buffer[offset] = 0x00
                token.cancel()
                return 1
            }

            override fun mark(readlimit: Int) = Unit

            override fun reset() {
                resets++
            }

            override fun markSupported(): Boolean = true
        }

        assertThrows(OperationCancelledException::class.java) {
            DirectDownloadWriter.peek(stream, token)
        }
        assertEquals(1, reads)
        assertEquals(1, resets)
    }

    @Test
    fun rejectsHttpPartialAndErrorResponsesWithoutTouchingDevice() {
        val body = byteArrayOf(0x01, 0x02, 0x03)
        val cases = listOf(
            HttpReply(206, body, contentRange = "bytes 0-2/3") to
                "Server returned partial content (HTTP 206).",
            HttpReply(200, body, contentRange = "bytes 0-2/3") to
                "Server returned an unsolicited Content-Range header.",
            HttpReply(503) to
                "Server returned unexpected HTTP status 503.",
        )
        for ((reply, expectedMessage) in cases) {
            withHttpServer(reply) { baseUrl ->
                val device = MemoryBlockDevice(4096)
                device.fill(0x42)
                val error = assertThrows(IOException::class.java) {
                    DirectDownloadWriter(device).write("$baseUrl/download", null) {}
                }
                assertEquals(expectedMessage, error.message)
                assertDeviceUntouched(device)
            }
        }
    }

    @Test
    fun writesDownloadFromHttpOkResponse() {
        val body = ByteArray(4096) { (it % 251).toByte() }
        withHttpServer(HttpReply(200, body)) { baseUrl ->
            val device = MemoryBlockDevice(body.size.toLong().roundUp(512))

            val written = DirectDownloadWriter(device).write("$baseUrl/image.iso", sha256(body)) {}

            assertEquals(body.size.toLong(), written)
            assertArrayEquals(body, device.bytes.copyOf(body.size))
        }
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

    private fun tempFile(suffix: String, bytes: ByteArray): String {
        val file = File.createTempFile("rufid-download-test", suffix)
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file.toURI().toURL().toString()
    }

    private fun assertDeviceUntouched(device: MemoryBlockDevice) {
        assertEquals(0, device.writeCalls)
        assertEquals(0, device.seekCalls)
        assertEquals(0, device.flushCalls)
        assertTrue(device.bytes.all { it == 0x42.toByte() })
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun Long.roundUp(multiple: Long) = this + (multiple - this % multiple) % multiple

    private class MemoryBlockDevice(
        override val sizeBytes: Long,
        override val blockSize: Int = 512,
    ) : SeekableBlockDevice {
        val bytes = ByteArray(sizeBytes.toInt())
        var writeCalls = 0
        var seekCalls = 0
        var flushCalls = 0
        private var position = 0

        fun fill(value: Int) {
            bytes.fill(value.toByte())
        }

        override fun seek(byteOffset: Long) {
            seekCalls++
            position = byteOffset.toInt()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            bytes.copyInto(buffer, offset, position, position + length)
            position += length
            return length
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            writeCalls++
            buffer.copyInto(bytes, position, offset, offset + length)
            position += length
        }

        override fun flush() {
            flushCalls++
        }

        override fun close() = Unit
    }
}
