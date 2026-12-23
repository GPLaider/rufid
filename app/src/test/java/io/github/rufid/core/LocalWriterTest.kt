package io.github.rufid.core

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class LocalWriterTest {
    private val page = 8388608
    private val length = 3 * page + 37

    private class Target(n: Int) : ReadbackTarget {
        override val blockSize = 512
        override val verifiedWriteLimitBytes = 8388608
        override val comparisonLimitBytes = 8388608
        val data = ByteArray(n + 512)
        override val sizeBytes = data.size.toLong()
        var position = 0
        var active: FileChannel? = null
        var requests = 0
        var closes = 0
        var written = 0
        var readBack = 0

        override fun observeLocalImage(channel: FileChannel, length: Long, checkActive: () -> Unit): Closeable {
            checkActive()
            check(active == null && channel.isOpen && channel.position() == 0L && channel.size() == length)
            requests++
            active = channel
            return Closeable {
                check(active === channel && channel.isOpen)
                active = null
                closes++
            }
        }
        override fun seek(byteOffset: Long) { position = byteOffset.toInt() }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            buffer.copyInto(data, position, offset, offset + length)
            written += length
            position += length
        }
        override fun compare(expected: ByteArray, offset: Int, length: Int): Int {
            check(active == null)
            for (i in 0 until length) if (data[position+i] != expected[offset+i]) return i
            readBack += length
            position += length
            return -1
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("Unexpected read")
        override fun flush() = Unit
        override fun close() = Unit
    }

    private class FilePass(f: File, val requireLock: Boolean) : FileInputStream(f) {
        var consumed = 0
        var closed = false
        override fun read(): Int {
            if (requireLock) check(Thread.holdsLock(channel))
            return super.read().also { if (it >= 0) consumed++ }
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (requireLock) check(Thread.holdsLock(channel))
            return super.read(b, off, len).also { if (it > 0) consumed += it }
        }
        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun fixture(body: (File, Target, ByteArray) -> Unit) {
        val path = Files.createTempFile("rufid-source-", ".img")
        val bytes = ByteArray(length).also { Random(84008).nextBytes(it) }
        bytes[0] = 42
        try {
            Files.write(path, bytes)
            body(path.toFile(), Target(length), bytes)
        } finally {
            check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) == length.toLong())
            Files.delete(path)
        }
    }

    @Test fun onlyTheFirstStreamIsBoundAndEveryRawByteIsReadTwice() {
        for (ahead in listOf(true, false)) fixture { f, target, bytes ->
            val streams = mutableListOf<FilePass>()
            val writer = RawImageWriter(target, page, ahead) { true }
            val result = writer.writeAndVerify({
                FilePass(f, streams.isEmpty()).also { streams.add(it) }
            }, length.toLong(), true) {}
            assertEquals(VerifyResult(true, length.toLong()), result)
            assertEquals(2, streams.size)
            assertTrue(streams.all { it.closed && it.consumed == length })
            assertEquals(1, target.requests)
            assertEquals(1, target.closes)
            assertEquals(3 * page + 512, target.written)
            assertEquals(target.written, target.readBack)
            assertArrayEquals(bytes.copyOf(target.written), target.data.copyOf(target.written))
        }
    }

    @Test fun absenceOfConsentAndNonFileStreamsStaySequential() {
        for (kind in 0..2) fixture { f, target, bytes ->
            var calls = 0
            val writer = if (kind == 0) RawImageWriter(target, page)
            else RawImageWriter(target, page, localFile = { calls++; false })
            val open: () -> InputStream = if (kind == 2) ({ bytes.inputStream() }) else ({ FileInputStream(f) })
            assertTrue(checkNotNull(writer.writeAndVerify(open, length.toLong(), true) {}).matched)
            assertEquals(if (kind == 1) 1 else 0, calls)
            assertEquals(0, target.requests)
            assertEquals(0, target.closes)
            assertArrayEquals(bytes, target.data.copyOf(length))
        }
    }

    @Test fun independentVerificationSeesAChangeToTheLastByte() = fixture { f, target, data ->
        var opens = 0
        val writer = RawImageWriter(target, page, localFile = { true })
        val r = writer.writeAndVerify({
            if (++opens == 2) RandomAccessFile(f, "rw").use {
                it.seek(length - 1L)
                it.write(data.last().toInt() xor 1)
            }
            FilePass(f, opens == 1)
        }, length.toLong(), true) {}
        assertEquals(VerifyResult(false, length - 1L, length - 1L), r)
        assertEquals(2, opens)
        assertEquals(1, target.requests)
        assertEquals(1, target.closes)
        assertArrayEquals(data, target.data.copyOf(length))
    }

    @Test fun sourceFailureAndCancellationCloseTheBindingBeforeTheFile() {
        for (cancel in listOf(false, true)) fixture { f, target, _ ->
            val token = CancellationToken.active()
            val writer = RawImageWriter(target, page, localFile = { true })
            val broken = object : FileInputStream(f) {
                var closed = false
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    check(Thread.holdsLock(channel))
                    if (!cancel) throw IOException("Source unavailable")
                    token.cancel()
                    return super.read(b, off, len)
                }
                override fun close() {
                    check(target.active == null)
                    closed = true
                    super.close()
                }
            }
            val failure = assertThrows(IOException::class.java) {
                writer.writeAndVerify({ broken }, length.toLong(), true, token) {}
            }
            assertEquals(cancel, failure is OperationCancelledException)
            assertTrue(broken.closed)
            assertEquals(1, target.requests)
            assertEquals(1, target.closes)
            assertEquals(0, target.written)
            assertEquals(0, target.readBack)
        }
    }
}
