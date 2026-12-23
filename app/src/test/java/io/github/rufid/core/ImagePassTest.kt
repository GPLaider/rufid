package io.github.rufid.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class ImagePassTest {
    private val owner = Thread.currentThread()

    @Test fun readsAheadOneBatchWhileUsbIoStaysOnTheCaller() {
        val data = ByteArray(8 * 512 + 137) { (it * 73 + it / 431).toByte() }
        val ahead = CountDownLatch(1)
        val reads = AtomicInteger()
        val input = object : ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (reads.incrementAndGet() > 1) {
                    assertNotSame(owner, Thread.currentThread())
                    ahead.countDown()
                }
                return super.read(b, off, len)
            }
        }
        val pass = ImagePass(512)
        val seen = mutableSetOf<ByteArray>()
        var total = 0
        assertEquals(data.size.toLong(), pass.consume(input, data.size.toLong(), CancellationToken.None, true) { b, n, offset ->
            if (total == 0) {
                assertTrue(ahead.await(5, TimeUnit.SECONDS))
                assertEquals(2, reads.get())
            }
            assertSame(owner, Thread.currentThread())
            assertEquals(total.toLong(), offset)
            assertArrayEquals(data.copyOfRange(total, total+n), b.copyOf(n))
            total += n
            seen.add(b)
            true
        })
        assertEquals(2, seen.size)
        assertEquals(data.size, total)
        val changed = data.reversedArray()
        pass.consume(changed.inputStream(), 0L, CancellationToken.None, true) { b, n, at ->
            assertTrue(b in seen)
            assertArrayEquals(changed.copyOfRange(at.toInt(), at.toInt()+n), b.copyOf(n))
            true
        }
    }

    @Test fun readerErrorKeepsItsTypeAndStopsBeforeTheNextWrite() {
        val error = IOException("bad source")
        val source = object : ByteArrayInputStream(ByteArray(4096)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (Thread.currentThread() !== owner) throw error
                return super.read(b, off, len)
            }
        }
        var writes = 0
        assertSame(error, assertThrows(IOException::class.java) {
            ImagePass(512).consume(source, 4096, CancellationToken.None, true) { _, _, _ -> writes++; true }
        })
        assertEquals(1, writes)
    }

    @Test fun cancellationAndInvalidReadCountsNeverReuseStaleData() {
        for (invalid in listOf(-2, 0, 513)) {
            val source = object : ByteArrayInputStream(ByteArray(4096)) {
                override fun read(b: ByteArray, off: Int, len: Int) =
                    if (Thread.currentThread() === owner) super.read(b, off, len) else invalid
            }
            var visits = 0
            assertThrows(IOException::class.java) {
                ImagePass(512).consume(source, 0L, CancellationToken.None, true) { _, _, _ -> visits++; true }
            }
            assertEquals(1, visits)
        }
        val token = CancellationToken.active()
        var delivered = 0
        assertThrows(OperationCancelledException::class.java) {
            ImagePass(512).consume(ByteArray(4096).inputStream(), 0L, token, true) { _, _, _ ->
                delivered++
                token.cancel()
                true
            }
        }
        assertEquals(1, delivered)
    }

    @Test fun failedWriteStopsReadAheadBeforeClosingTheSource() {
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val stream = object : ByteArrayInputStream(ByteArray(4096)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (Thread.currentThread() !== owner) {
                    requested.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    finished.countDown()
                }
                return super.read(b, off, len)
            }
        }
        val error = IOException("unconfirmed write")
        assertSame(error, assertThrows(IOException::class.java) {
            ImagePass(512).consume(stream, 0, CancellationToken.None, true) { _, _, _ ->
                assertTrue(requested.await(5,TimeUnit.SECONDS))
                release.countDown()
                throw error
            }
        })
        assertEquals(0, finished.count)
        assertEquals(4096 - 1024, stream.available())
    }

    @Test fun fullAndPartialFileReadsMatchOnBothPasses() {
        val file = File.createTempFile("rufid", ".img")
        try {
            val content = ByteArray(2097152 + 719) { (it + it / 707).toByte() }
            for (gzip in listOf(false, true)) {
                if (gzip) GZIPOutputStream(file.outputStream()).use { it.write(content) }
                else file.writeBytes(content)
                assertTrue(file.inputStream().use { it.supportsReadAhead() })
                val storage = ByteArray(3 * 1048576) { 99 }
                val dev = object : SeekableBlockDevice {
                    override val blockSize = 4096
                    override val sizeBytes = storage.size.toLong()
                    var pos = 0
                    override fun seek(byteOffset: Long) { pos = byteOffset.toInt() }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        assertSame(owner, Thread.currentThread())
                        buffer.copyInto(storage, pos, offset, offset+length)
                        pos += length
                    }
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        assertSame(owner, Thread.currentThread())
                        storage.copyInto(buffer, offset, pos, pos+length)
                        pos += length
                        return length
                    }
                    override fun flush() = Unit
                    override fun close() = Unit
                }
                var opens = 0
                val result = RawImageWriter(dev, 1048576).writeAndVerify({
                    opens++
                    file.inputStream()
                }, file.length(), true) { assertSame(owner, Thread.currentThread()) }
                assertTrue(result!!.matched)
                assertEquals(2, opens)
                assertArrayEquals(content, storage.copyOf(content.size))
                assertTrue(storage.copyOfRange(content.size,2097152+4096).all { it == 0.toByte() })
                assertTrue(storage.copyOfRange(2097152+4096,storage.size).all { it == 99.toByte() })
            }
        } finally { file.delete() }
    }
}
