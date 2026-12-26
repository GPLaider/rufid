package io.github.rufid.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockDeviceBackupHardeningTest {

    @Test
    fun shortReadFailsInsteadOfExportingStaleBufferBytes() {
        val source = ByteArray(4096) { index -> ((index / 7) * 3 + index % 11).toByte() }
        val device = TrackingDevice(source, blockSize = 512).apply {
            shortAfterReads = 1
        }
        val output = ByteArrayOutputStream()

        val error = assertThrows(IOException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(output, byteCount = 4096) {}
        }

        assertTrue(error.message.orEmpty().contains("Short backup read"))
        assertEquals(2048, output.size())
        assertArrayEquals(source.copyOfRange(0, 2048), output.toByteArray())
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun rejectsOutOfRangeLengthBeforeTouchingOutputOrDevice() {
        val device = TrackingDevice(ByteArray(4096), blockSize = 512)
        val rawOutput = ByteArrayOutputStream()
        val gzipOutput = ByteArrayOutputStream()

        assertThrows(IllegalArgumentException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(rawOutput, byteCount = 4097) {}
        }
        assertThrows(IllegalArgumentException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(gzipOutput, byteCount = -1) {}
        }
        assertThrows(IllegalArgumentException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(gzipOutput, byteCount = 4097, compressGzip = true) {}
        }

        assertEquals(0, rawOutput.size())
        assertEquals(0, gzipOutput.size())
        assertEquals(0, device.readCount)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
    }

    @Test
    fun preservesExactPrefixRawAndGzipWithoutTakingStreamOwnership() {
        val source = ByteArray(4096) { index -> ((index * 13 + 5) and 0xff).toByte() }
        val device = TrackingDevice(source, blockSize = 512)
        val prefix = byteArrayOf(9, 8, 7)
        val rawStream = TrackingOutput(prefix)
        val gzipStream = TrackingOutput()

        BlockDeviceBackup(device, bufferSize = 2048).backup(
            output = rawStream,
            byteCount = 3000,
            compressGzip = false,
        ) {}

        val rawBytes = rawStream.toByteArray()
        assertArrayEquals(prefix + source.copyOfRange(0, 3000), rawBytes)
        assertTrue(rawStream.flushCount > 0)
        assertFalse(rawStream.closed)

        BlockDeviceBackup(device, bufferSize = 2048).backup(
            output = gzipStream,
            byteCount = 3000,
            compressGzip = true,
        ) {}

        assertTrue(gzipStream.flushCount > 0)
        assertFalse(gzipStream.closed)
        val decoded = GZIPInputStream(ByteArrayInputStream(gzipStream.toByteArray())).use { it.readBytes() }
        assertArrayEquals(source.copyOfRange(0, 3000), decoded)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun fourKDeviceNonalignedEndNeverExportsTrailingBytes() {
        val size = 40 * 2048
        val byteCount = 33 * 2048L
        val source = ByteArray(size) { index -> ((index % 251) + 1).toByte() }
        for (index in byteCount.toInt() until size) {
            source[index] = ((index * 17) and 0xff).toByte()
        }
        val device = TrackingDevice(source, blockSize = 4096)

        val rawStream = TrackingOutput()
        BlockDeviceBackup(device, bufferSize = 8192).backup(
            output = rawStream,
            byteCount = byteCount,
            compressGzip = false,
        ) {}

        val rawBytes = rawStream.toByteArray()
        assertEquals(byteCount.toInt(), rawBytes.size)
        assertArrayEquals(source.copyOfRange(0, byteCount.toInt()), rawBytes)
        assertFalse(rawBytes.contentEquals(source))
        assertFalse(rawStream.closed)

        val gzipStream = TrackingOutput()
        BlockDeviceBackup(device, bufferSize = 8192).backup(
            output = gzipStream,
            byteCount = byteCount,
            compressGzip = true,
        ) {}
        val decoded = GZIPInputStream(ByteArrayInputStream(gzipStream.toByteArray())).use { it.readBytes() }
        assertEquals(byteCount.toInt(), decoded.size)
        assertArrayEquals(source.copyOfRange(0, byteCount.toInt()), decoded)
        assertFalse(gzipStream.closed)

        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun gzipFailureReleasesStreamWithoutClosingCallerOutput() {
        val source = ByteArray(4096) { index -> ((index / 5) * 7 + index % 13).toByte() }
        val device = TrackingDevice(source, blockSize = 512).apply {
            shortAfterReads = 1
        }
        val output = TrackingOutput()

        val error = assertThrows(IOException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(
                output = output,
                byteCount = 4096,
                compressGzip = true,
            ) {}
        }

        assertTrue(error.message.orEmpty().contains("Short backup read"))
        assertFalse(output.closed)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun cancellationStopsBackupWithoutWritingOrOwnershipTransfer() {
        val source = ByteArray(4096) { (it % 97).toByte() }
        val device = TrackingDevice(source, blockSize = 512)
        val token = CancellationToken.active().also { it.cancel() }
        val output = TrackingOutput()

        assertThrows(OperationCancelledException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(
                output = output,
                byteCount = 4096,
                compressGzip = true,
                cancellationToken = token,
            ) {}
        }

        assertEquals(0, output.size())
        assertFalse(output.closed)
        assertEquals(0, device.readCount)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)

        val progressToken = CancellationToken.active()
        val progressOutput = ByteArrayOutputStream()
        assertThrows(OperationCancelledException::class.java) {
            BlockDeviceBackup(device, bufferSize = 2048).backup(
                output = progressOutput,
                byteCount = 4096,
                cancellationToken = progressToken,
            ) { progress ->
                if (progress.phase == Progress.Phase.Writing && progress.bytesDone == 2048L) {
                    progressToken.cancel()
                }
            }
        }
        assertEquals(2048, progressOutput.size())
        assertArrayEquals(source.copyOfRange(0, 2048), progressOutput.toByteArray())
    }

    private class TrackingOutput(prefix: ByteArray = ByteArray(0)) : OutputStream() {
        private val buffer = ByteArrayOutputStream().apply {
            if (prefix.isNotEmpty()) write(prefix, 0, prefix.size)
        }
        var flushCount = 0
        var closed = false

        fun toByteArray(): ByteArray = buffer.toByteArray()
        fun size(): Int = buffer.size()

        override fun write(oneByte: Int) {
            buffer.write(oneByte)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            buffer.write(bytes, offset, length)
        }

        override fun flush() {
            flushCount++
        }

        override fun close() {
            closed = true
            throw AssertionError("Backup must not close the caller stream")
        }
    }

    private class TrackingDevice(
        private val bytes: ByteArray,
        override val blockSize: Int,
        override val sizeBytes: Long = bytes.size.toLong(),
    ) : SeekableBlockDevice {
        var position = 0L
        var readCount = 0
        var writeCount = 0
        var flushCount = 0
        var closed = false
        var shortAfterReads = -1

        override fun seek(byteOffset: Long) {
            if (byteOffset < 0 || byteOffset > sizeBytes) throw IOException("Bad seek $byteOffset")
            position = byteOffset
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            readCount++
            if (position >= sizeBytes) return -1
            var requested = minOf(length.toLong(), sizeBytes - position).toInt()
            if (shortAfterReads >= 0 && readCount > shortAfterReads) {
                requested--
            }
            if (requested <= 0) return 0
            val start = position.toInt()
            val copied = minOf(requested, bytes.size - start)
            bytes.copyInto(buffer, offset, start, start + copied)
            position += requested
            return requested
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            writeCount++
            throw AssertionError("Backup must not write to the device")
        }

        override fun flush() {
            flushCount++
            throw AssertionError("Backup must not flush the device")
        }

        override fun close() {
            closed = true
        }
    }
}
