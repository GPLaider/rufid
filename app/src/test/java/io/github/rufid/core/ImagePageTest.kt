package io.github.rufid.core

import io.github.gplaider.libusboid.ReadbackPage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** HotSpot direct buffers lack arrays. Unequal offset slices expose any base-zero assumptions. */
class ImagePageTest {
    private val m = 1048576
    private val page = 8 * m

    private inner class Target(
        val image: ByteArray, override val blockSize: Int, val fault: Long = -1,
        private val badAllocation: Int = -1,
    ) : ReadbackTarget {
        override val verifiedWriteLimitBytes = page
        override val comparisonLimitBytes = page * 3
        override val pagedReadback = true
        override val sizeBytes: Long = 64L * m
        val buffers = arrayListOf<ByteBuffer>()
        var at = 0
        var writes = 0
        var reads = 0
        var groups = 0
        var flushed = false
        override val pageAllocator: (Int) -> ByteBuffer = { size ->
            check(size == page && buffers.size < 2)
            val data = ByteArray(size + 29) { 0x36 }
            when {
                buffers.size == badAllocation -> buffers.first().duplicate()
                else -> ByteBuffer.wrap(data, 3 + 9 * buffers.size, size).slice().also { buffers.add(it) }
            }
        }
        fun guards() {
            for (p in buffers) {
                assertEquals(0, p.position())
                assertEquals(page, p.limit())
                val a = p.array()
                for (i in 0 until p.arrayOffset()) assertEquals(0x36, a[i].toInt())
                for (i in p.arrayOffset() + page until a.size) assertEquals(0x36, a[i].toInt())
            }
        }
        override fun seek(byteOffset: Long) { check(byteOffset == 0L); at = 0 }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("Unexpected read")
        override fun write(buffer: ByteArray, offset: Int, length: Int) = error("Unexpected array output")
        override fun close() = Unit
        private fun exact(bytes: ByteArray, offset: Int, n: Int) {
            check(buffers.single { it.array() === bytes }.arrayOffset() == offset)
            check(n in blockSize..page && n % blockSize == 0)
            val valid = minOf(n, image.size - at)
            check(valid > 0 && n - valid < blockSize)
            check(ByteBuffer.wrap(bytes, offset, valid) == ByteBuffer.wrap(image, at, valid))
            for (i in valid until n) check(bytes[offset + i].toInt() == 0)
            at += n
        }
        override fun writePage(page: ByteBuffer, length: Int) {
            check(!flushed && buffers.any { it === page })
            exact(page.array(), page.arrayOffset(), length)
            writes++
        }
        override fun flush() { check(at >= image.size); flushed = true }
        override fun compare(expected: ByteArray, offset: Int, length: Int): Int {
            check(flushed)
            val bad = fault - at
            exact(expected, offset, length)
            reads++
            return if (bad in 0L until length.toLong()) bad.toInt() else -1
        }
        override fun compareSlices(first: ReadbackPage, length: Int, next: () -> ReadbackPage): Int {
            groups++
            check(length in page + 1..comparisonLimitBytes)
            var consumed = 0
            while (consumed < length) {
                val current = if (consumed == 0) first else next()
                val n = minOf(page, length - consumed)
                val bad = compare(current.bytes, current.offset, n)
                if (bad >= 0) return consumed + bad
                consumed += n
            }
            return -1
        }
    }

    @Test fun sourceAndZeroPaddingKeepOffsetsOnEveryPageOfBothPasses() {
        for (count in 4..6) {
            val last = page * (count - 1)
            val data = ByteArray(last + 37) { (it * 7 + it / 2603).toByte() }
            val file = File.createTempFile("slice", ".img")
            try {
                file.writeBytes(data)
                for (block in listOf(512, 4096)) for (ahead in listOf(true, false)) {
                    for (bad in listOf(-1L, page - 1L, page.toLong(), last + 36L, last + block - 1L)) {
                        val target = Target(data, block, bad)
                        var opened = 0
                        val result = RawImageWriter(target, page).writeAndVerify({
                            opened++
                            if (ahead) file.inputStream() else ByteArrayInputStream(data)
                        }, data.size.toLong(), true) {}
                        assertEquals(2, opened)
                        assertEquals(count, target.writes)
                        assertEquals(if (bad < 0) count else (bad / page).toInt() + 1, target.reads)
                        assertEquals(if (ahead) 2 else 1, target.buffers.size)
                        assertEquals(if (count > 4 && (bad < 0 || bad >= 3L * page)) 2 else 1, target.groups)
                        assertEquals(bad < 0, result!!.matched)
                        assertEquals(if (bad < 0) null else bad, result.mismatchOffset)
                        assertEquals(if (bad < 0) data.size.toLong() else minOf(bad, data.size.toLong()), result.checkedBytes)
                        target.guards()
                    }
                }
            } finally {
                file.delete()
            }
        }
    }

    @Test fun aliasedPagesAndIneligibleImagesFailBeforeFirstWrite() {
        val target = Target(ByteArray(0), 512, badAllocation = 1)
        val writer = RawImageWriter(target, page)
        val file = File.createTempFile("alias", ".img")
        try {
            RandomAccessFile(file, "rw").use { it.setLength(3L * page) }
            assertThrows(IllegalArgumentException::class.java) {
                RawImageWriter(target, 1048576).writeCounting(ByteArrayInputStream(ByteArray(512)), 512) {}
            }
            for (size in listOf(0L, page.toLong(), 3L * page - 1)) {
                assertThrows(IllegalArgumentException::class.java) {
                    writer.writeAndVerify({ error("Unexpected source read") }, size, true) {}
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                writer.writeAndVerify({ file.inputStream() }, file.length(), false) {}
            }
            assertThrows(IllegalArgumentException::class.java) {
                writer.writeAndVerify({ file.inputStream() }, file.length(), true) {}
            }
            assertEquals(0, target.writes)
            target.guards()
        } finally {
            file.delete()
        }
    }

    @Test fun truncatedSourceInEitherPassCannotFinish() {
        val data = ByteArray(3 * page + 190) { 4 }
        for (which in 1..2) {
            val target = Target(data, 4096)
            var opened = 0
            assertThrows(IOException::class.java) {
                RawImageWriter(target, page).writeAndVerify({
                    opened++
                    ByteArrayInputStream(data, 0, data.size - if (opened == which) 1 else 0)
                }, data.size.toLong(), true) {}
            }
            assertEquals(which, opened)
            assertEquals(if (which == 1) 3 else 4, target.writes)
            target.guards()
        }
    }
}
