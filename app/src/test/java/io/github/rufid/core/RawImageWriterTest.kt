package io.github.rufid.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPOutputStream

class RawImageWriterTest {
    @Test
    fun writesFinalPartialBlockWithZeroPadding() {
        val device = MemoryBlockDevice(sizeBytes = 1024)
        val writer = RawImageWriter(device, bufferSize = 512)

        writer.write(ByteArrayInputStream(byteArrayOf(1, 2, 3)), imageSize = 3) {}

        assertArrayEquals(byteArrayOf(1, 2, 3), device.bytes.copyOfRange(0, 3))
        assertEquals(0, device.bytes[3].toInt())
        assertTrue(device.flushed)
    }

    @Test
    fun rejectsWritesThatWouldExceedDeviceCapacity() {
        val device = MemoryBlockDevice(sizeBytes = 512)
        val writer = RawImageWriter(device, bufferSize = 512)

        assertThrows(IOException::class.java) {
            writer.write(ByteArrayInputStream(ByteArray(513)), imageSize = 513) {}
        }
    }

    @Test
    fun rejectsShortInputWhenExpectedSizeIsKnown() {
        val device = MemoryBlockDevice(sizeBytes = 2048)
        val writer = RawImageWriter(device, bufferSize = 512)

        assertThrows(IOException::class.java) {
            writer.write(ByteArrayInputStream(ByteArray(10)), imageSize = 11) {}
        }
    }

    private fun compressed(data: ByteArray) = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(data) }
    }.toByteArray()

    private fun slow(bytes: ByteArray) = object : ByteArrayInputStream(bytes) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 1))
    }

    @Test fun splitHeaderAndUnalignedGzipVerifyThroughBothEntryPoints() {
        val device = MemoryBlockDevice(sizeBytes = 4096)
        val data = ByteArray(2051) { (it * 41).toByte() }
        val stored = compressed(data)
        val result = RawImageWriter(device, 1024).writeAndVerify({ slow(stored) }, stored.size.toLong(), true) {}
        assertTrue(result!!.matched)
        assertArrayEquals(data, device.bytes.copyOf(data.size))
        val manual = BlockDeviceVerifier(device, 1024)
        val verified = manual.verifyPossiblyCompressed(slow(stored), stored.size.toLong()) {}
        assertEquals(result, verified)
        device.bytes[2050]++
        assertEquals(2050L, manual.verifyPossiblyCompressed(slow(stored), stored.size.toLong()) {}.mismatchOffset)
    }

    @Test fun invalidSourceStopsBeforeFirstWrite() {
        val device = MemoryBlockDevice(sizeBytes = 4096)
        val writer = RawImageWriter(device, 1024)
        val stalled = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        assertThrows(IOException::class.java) { writer.writePossiblyCompressed(stalled, 512) {} }
        assertThrows(IOException::class.java) { writer.write(ByteArray(511) { 7 }.inputStream(), 512) {} }
        assertThrows(IOException::class.java) { writer.writePossiblyCompressed(compressed(byteArrayOf()).inputStream(), 20) {} }
        assertTrue(device.bytes.all { it == 0.toByte() } && !device.flushed)
    }

    @Test fun cancellationDuringSourceReadDoesNotWriteAnotherBatch() {
        val token = CancellationToken.active()
        val device = MemoryBlockDevice(sizeBytes = 2048)
        val source = object : ByteArrayInputStream(ByteArray(2048) { 23 }) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (available() == 0) token.cancel()
                return n
            }
        }
        assertThrows(OperationCancelledException::class.java) {
            RawImageWriter(device, 1024).write(source, 2048, token) {}
        }
        assertArrayEquals(ByteArray(1024) { 23 }, device.bytes.copyOf(1024))
        assertArrayEquals(ByteArray(1024), device.bytes.copyOfRange(1024, 2048))
    }

    @Test fun exactLengthAndFullDeviceReadAreRequired() {
        val dev = MemoryBlockDevice(sizeBytes = 4096)
        for (len in listOf(511, 513)) {
            assertThrows(IOException::class.java) {
                BlockDeviceVerifier(dev).verify(ByteArray(len).inputStream(), 512) {}
            }
        }
        val short = object : SeekableBlockDevice by dev {
            override fun read(buffer: ByteArray, offset: Int, length: Int) = length - 1
        }
        assertThrows(IOException::class.java) {
            BlockDeviceVerifier(short).verify(ByteArray(512).inputStream(), 512) {}
        }
    }

    @Test fun autoVerifyRejectsReopenedImageWithAppendedData() {
        val dev = MemoryBlockDevice(sizeBytes = 4096)
        var attempt = 0
        assertThrows(IOException::class.java) {
            RawImageWriter(dev).writeAndVerify({ ByteArray(512 + attempt++).inputStream() }, 512, true) {}
        }
    }

    @Test fun stalePaddingAfterFirstPassIsDetectedAcrossSectorSizes() {
        for (sector in listOf(512, 4096, 65536)) {
            val data = ByteArray(sector * 2 + 11) { (it * 13).toByte() }
            for (pos in listOf(data.size, sector * 3 - 1)) {
                val dev = MemoryBlockDevice(sector, 4L * sector)
                val stored = compressed(data)
                var opened = 0
                val result = RawImageWriter(dev, sector * 2).writeAndVerify({
                    if (++opened == 2) dev.bytes[pos] = 1
                    stored.inputStream()
                }, stored.size.toLong(), true) {}
                assertEquals(pos.toLong(), result!!.mismatchOffset)
                assertEquals(data.size.toLong(), result.checkedBytes)
                dev.bytes[pos] = 0
                dev.bytes[sector * 3] = 17
                val ok = BlockDeviceVerifier(dev, sector).verify(data.inputStream(), 0) {}
                assertTrue(ok.matched)
                assertEquals(data.size.toLong(), ok.checkedBytes)
            }
        }
    }

    @Test fun knownCapacityAndFullBatchOverrunFailBeforeWriting() {
        for ((reported, actual) in listOf(1536L to 1536, 1024L to 1025)) {
            val dev = MemoryBlockDevice(512, 1024)
            val bytes = ByteArray(actual) { 13 }
            assertThrows(IOException::class.java) {
                RawImageWriter(dev, 1024).write(bytes.inputStream(), reported) {}
            }
            assertArrayEquals(ByteArray(1024), dev.bytes)
            assertTrue(!dev.flushed)
        }
    }

    @Test fun multiMemberGzipWorksWithZeroAvailableAndOneByteReads() {
        val data = ByteArray(11330) { it.toByte() }
        val packed = compressed(data.copyOf(4301)) + compressed(byteArrayOf()) +
            compressed(data.copyOfRange(4301, data.size))
        val dev = MemoryBlockDevice(512, 16384)
        val result = RawImageWriter(dev, 4096).writeAndVerify({
            object : ByteArrayInputStream(packed) {
                override fun available() = 0
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
            }
        }, packed.size.toLong(), true) {}
        assertEquals(data.size.toLong(), result!!.checkedBytes)
        assertArrayEquals(data, dev.bytes.copyOf(data.size))
    }

    @Test fun rejectsCorruptGzipTrailersHeadersAndCompressedLength() {
        val valid = compressed(ByteArray(1024) { 1 })
        val cases = listOf(
            valid + byteArrayOf(31, -117, 8),
            valid + byteArrayOf(1, 0),
            valid.copyOf().apply { this[3] = 32 },
            valid.copyOf().apply { this[size - 8]++ },
            valid.copyOf().apply { this[size - 4]++ },
            valid.copyOf(valid.size - 1),
        )
        for ((data, length) in cases.map { it to it.size } +
            listOf(valid to valid.size + 1, valid to valid.size - 1)) {
            val dev = MemoryBlockDevice(512, 4096)
            assertThrows("size=$length", IOException::class.java) {
                RawImageWriter(dev, 2048).writePossiblyCompressed(data.inputStream(), length.toLong()) {}
            }
            assertTrue(dev.bytes.all { it == 0.toByte() })
        }
    }

    @Test fun compressedSizeCanExceedTargetWhenTheDecodedImageFits() {
        val bytes = ByteArray(4096).also { java.util.Random(448L).nextBytes(it) }
        val source = compressed(bytes)
        assertTrue(source.size > bytes.size)
        val target = MemoryBlockDevice(4096, 4096)
        val result = RawImageWriter(target, 4096).writeAndVerify({
            source.inputStream()
        }, source.size.toLong(), true) {}
        assertTrue(result!!.matched)
        assertArrayEquals(bytes, target.bytes)
        assertThrows(IOException::class.java) {
            BlockDeviceVerifier(target, 4096).verify(source.inputStream(), source.size.toLong()) {}
        }
    }

    @Test fun invalidGzipAfterAFullBatchAndNegativeSizesDoNotPass() {
        val target = MemoryBlockDevice(512, 4096)
        val source = compressed(ByteArray(4096) { 7 })
        val extra = source + byteArrayOf(0, 9)
        val writer = RawImageWriter(target, 4096)
        assertThrows(IOException::class.java) {
            writer.writePossiblyCompressed(extra.inputStream(), extra.size.toLong()) {}
        }
        assertThrows(IllegalArgumentException::class.java) {
            writer.writePossiblyCompressed(source.inputStream(), -1L) {}
        }
        assertTrue(target.bytes.all { it.toInt() == 0 })
    }

    private class MemoryBlockDevice(
        override val blockSize: Int = 512,
        override val sizeBytes: Long,
    ) : SeekableBlockDevice {
        val bytes = ByteArray(sizeBytes.toInt())
        var flushed = false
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

        override fun flush() {
            flushed = true
        }

        override fun close() = Unit
    }
}
