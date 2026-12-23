package io.github.rufid.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class GzipImageInputTest {
    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { raw ->
        GZIPOutputStream(raw).use { it.write(bytes) }
    }.toByteArray()

    private fun decorated(bytes: ByteArray, extra: Int): ByteArray {
        val plain = gzip(bytes)
        val header = plain.copyOf(10).apply { this[3] = 31 } +
            byteArrayOf(extra.toByte(), (extra ushr 8).toByte()) + ByteArray(extra) { it.toByte() } +
            "image.raw".toByteArray() + byteArrayOf(0) + "sample".toByteArray() + byteArrayOf(0)
        val crc = CRC32().apply { update(header) }.value.toInt()
        return header + byteArrayOf(crc.toByte(), (crc ushr 8).toByte()) + plain.copyOfRange(10, plain.size)
    }

    private fun unpack(
        packed: ByteArray, chunk: Int = 65536, token: CancellationToken = CancellationToken.None,
    ): ByteArray {
        val source = object : ByteArrayInputStream(packed) {
            override fun available() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, chunk))
        }
        return GzipImageInput(source, packed.size.toLong(), token).use { stream ->
            assertEquals(0, stream.read(ByteArray(1), 1, 0))
            stream.readBytes().also { assertEquals(-1, stream.read()) }
        }
    }

    @Test fun recognizesOptionalHeadersSpanningMultipleInputBuffers() {
        val first = ByteArray(65536) { (it / 5).toByte() }
        val second = ByteArray(131217).also { Random(7).nextBytes(it) }
        val packed = decorated(first, 65535) + gzip(ByteArray(0)) + decorated(second, 0)
        for (n in listOf(1, 7, 4095, 65536)) {
            assertArrayEquals(first + second, unpack(packed, n))
        }
    }

    @Test fun rejectsEachTruncationOfSecondMemberAndEveryTrailerOrHeaderChecksumBitFlip() {
        val first = gzip(byteArrayOf(2, 8))
        val second = decorated(byteArrayOf(3, 5, 7), 17)
        for (n in 1 until second.size) {
            assertThrows("Second member truncated at $n", IOException::class.java) {
                unpack(first + second.copyOf(n), 3)
            }
        }
        val headerEnd = 10 + 2 + 17 + 10 + 7
        for (n in listOf(headerEnd, headerEnd + 1) + (second.size - 8 until second.size)) {
            for (bit in 0..7) {
                val changed = second.copyOf()
                changed[n] = (changed[n].toInt() xor (1 shl bit)).toByte()
                assertThrows("byte=$n bit=$bit", IOException::class.java) { unpack(first + changed) }
            }
        }
    }

    @Test fun optionalFieldsMustTerminateAndDecoderRequiresProgress() {
        val valid = gzip(byteArrayOf(1))
        for (flags in listOf(2, 4, 8, 16, 32, 64, 128)) {
            val damaged = valid.copyOf(10).apply { this[3] = flags.toByte() } + ByteArray(7) { 7 }
            assertThrows(IOException::class.java) { unpack(damaged, 1) }
        }
        val source = object : ByteArrayInputStream(valid) {
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        GzipImageInput(source, 0, CancellationToken.None).use {
            assertThrows(IOException::class.java) { it.read() }
        }
        val cancelled = CancellationToken.active().also { it.cancel() }
        assertThrows(OperationCancelledException::class.java) { unpack(valid, token = cancelled) }
    }

    @Test fun boundedReadsAndCloseLeaveTheSourceOwnedByTheCaller() {
        val packed = gzip(ByteArray(4097) { it.toByte() })
        var closed = false
        val source = object : ByteArrayInputStream(packed) {
            override fun close() { closed = true }
        }
        val decoder = GzipImageInput(source, 0, CancellationToken.None)
        val bytes = ByteArray(4099) { 17 }
        assertThrows(IndexOutOfBoundsException::class.java) { decoder.read(bytes, -1, 2) }
        assertThrows(IndexOutOfBoundsException::class.java) { decoder.read(bytes, 4099, 1) }
        assertEquals(4097, decoder.read(bytes, 1, 4097))
        assertEquals(17, bytes.first().toInt())
        assertEquals(17, bytes.last().toInt())
        assertEquals(-1, decoder.read())
        decoder.close()
        decoder.close()
        assertFalse(closed)
        assertThrows(IOException::class.java) { decoder.read() }
    }
}
