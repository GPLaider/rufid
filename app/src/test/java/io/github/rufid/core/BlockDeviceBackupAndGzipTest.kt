package io.github.rufid.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockDeviceBackupAndGzipTest {

    @Test
    fun backupGzipAndRestoreWithAutoVerifyRoundTrips() {
        val original = ByteArray(128 * 1024) { i -> ((i / 64) * 7 + (i % 13)).toByte() }
        val sourceDevice = MemBlockDevice(original.copyOf())

        val compressedOut = ByteArrayOutputStream()
        BlockDeviceBackup(sourceDevice, bufferSize = 8192).backup(
            output = compressedOut,
            compressGzip = true,
        ) {}

        val gzBytes = compressedOut.toByteArray()
        assertTrue(RawImageWriter.isGzipHeader(gzBytes))
        assertTrue("Expected gzip backup to shrink repetitive data", gzBytes.size < original.size)

        val targetDevice = MemBlockDevice(ByteArray(original.size))
        val verify = RawImageWriter(targetDevice, bufferSize = 8192).writeAndVerify(
            openStream = { ByteArrayInputStream(gzBytes) },
            rawLength = gzBytes.size.toLong(),
            autoVerify = true,
        ) {}

        assertNotNull(verify)
        assertTrue(verify!!.matched)
        assertEquals(original.size.toLong(), verify.checkedBytes)
        assertArrayEquals(original, targetDevice.bytes)
    }

    @Test
    fun autoVerifyDetectsTargetCorruption() {
        val data = ByteArray(4096) { (it % 199).toByte() }
        var corrupted = false
        val corruptingDevice = object : MemBlockDevice(ByteArray(4096)) {
            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                super.write(buffer, offset, length)
                if (!corrupted && pos > 2048) {
                    bytes[2048] = (bytes[2048].toInt() xor 0xff).toByte()
                    corrupted = true
                }
            }
        }

        val verify = RawImageWriter(corruptingDevice, bufferSize = 1024).writeAndVerify(
            openStream = { ByteArrayInputStream(data) },
            rawLength = data.size.toLong(),
            autoVerify = true,
        ) {}

        assertNotNull(verify)
        assertFalse(verify!!.matched)
        assertEquals(2048L, verify.mismatchOffset)
    }

    private open class MemBlockDevice(
        val bytes: ByteArray,
    ) : SeekableBlockDevice {
        override val blockSize: Int = 512
        override val sizeBytes: Long = bytes.size.toLong()
        protected var pos = 0

        override fun seek(byteOffset: Long) {
            pos = byteOffset.toInt()
        }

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
