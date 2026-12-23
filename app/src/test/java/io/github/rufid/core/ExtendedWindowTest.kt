package io.github.rufid.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class ExtendedWindowTest {
    private val batch = 2097152
    private val window = 4 * batch

    private class Target(private val limit: Int, private val writeLimit: Int = 2097152) : ReadbackTarget {
        override val verifiedWriteLimitBytes: Int get() = writeLimit
        var failPlanning = false
        override val comparisonLimitBytes: Int get() {
            if (failPlanning) throw IOException("No verification buffer available")
            return limit
        }
        override val blockSize = 4096
        override val sizeBytes = 64L * 1048576
        val writes = mutableListOf<Int>()
        val comparisons = mutableListOf<Int>()
        var cursor = 0L
        var mismatch = -1L
        var invalid = false
        override fun seek(byteOffset: Long) { cursor = byteOffset }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            check(length in 1..writeLimit && length % blockSize == 0)
            writes.add(length)
            cursor += length
        }
        override fun compare(expected: ByteArray, offset: Int, length: Int): Int {
            check(length in 1..comparisonLimitBytes && length%blockSize == 0)
            comparisons.add(length)
            val bad = mismatch - cursor
            cursor += length
            return if (invalid) length else if (bad in 0L until length.toLong()) bad.toInt() else -1
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("Expected direct comparison")
        override fun close() = Unit
        override fun flush() = Unit
    }

    @Test fun explicitLargerWritesReuseBuffersWithoutSkippingSecondReadOrTail() {
        val image = ByteArray(window*2+37).also { java.util.Random(802).nextBytes(it) }
        for (size in listOf(window/2,window)) {
            val target = Target(window,size)
            var opens = 0
            val result = RawImageWriter(target,size).writeAndVerify({
                opens++
                image.inputStream()
            },image.size.toLong(),true) {}
            assertTrue(result!!.matched)
            assertEquals(image.size.toLong(),result.checkedBytes)
            assertEquals(2,opens)
            assertEquals(List(2*window/size) { size }+4096,target.writes)
            assertEquals(listOf(window,window,4096),target.comparisons)
            target.mismatch = image.size + 32L
            val mismatch = RawImageWriter(target,size).writeAndVerify({image.inputStream()},
                image.size.toLong(),true) {}
            assertFalse(mismatch!!.matched)
            assertEquals(image.size.toLong(),mismatch.checkedBytes)
            assertEquals(image.size+32L,mismatch.mismatchOffset)
        }
    }

    @Test fun largerReadsAloneCannotAuthorizeLargeWritesOrSinglePassEntryPoints() {
        val readsOnly = Target(window)
        assertThrows(IllegalArgumentException::class.java) {
            RawImageWriter(readsOnly, window).writeAndVerify({error("Must not open")}, window.toLong(), true) {}
        }
        assertTrue(readsOnly.writes.isEmpty())
        val qualified = Target(window, window)
        val writer = RawImageWriter(qualified, window)
        val input = byteArrayOf(73, 82, 99).inputStream()
        assertThrows(IllegalArgumentException::class.java) { writer.write(input, 3L) {} }
        assertEquals(3, input.available())
        assertThrows(IllegalArgumentException::class.java) { writer.writePossiblyCompressed(input, 3L) {} }
        assertTrue(qualified.writes.isEmpty())
    }

    @Test fun largeBatchesRejectGzipUnmeasuredOrUnsupportedInputBeforeWriting() {
        val target = Target(window,window)
        val writer = RawImageWriter(target,window)
        val image = ByteArray(window).also { java.util.Random(801).nextBytes(it) }
        for (length in listOf(-1L,0L,window-1L)) {
            assertThrows(IllegalArgumentException::class.java) {
                writer.writeAndVerify({error("Source must remain closed")},length,true) {}
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            writer.writeAndVerify({error("Must not open")},window.toLong(),false) {}
        }
        val unsupported = Target(batch,window)
        assertThrows(IOException::class.java) {
            RawImageWriter(unsupported,window).writeAndVerify({image.inputStream()},window.toLong(),true) {}
        }
        assertTrue(unsupported.writes.isEmpty())
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(image) }
        val compressed = output.toByteArray()
        assertTrue(compressed.size >= window)
        assertThrows(IOException::class.java) {
            writer.writeAndVerify({compressed.inputStream()},compressed.size.toLong(),true) {}
        }
        assertTrue(target.writes.isEmpty())
        assertTrue(target.comparisons.isEmpty())
        var opens = 0
        assertThrows(IOException::class.java) {
            writer.writeAndVerify({if (++opens == 1) image.inputStream() else compressed.inputStream()},
                window.toLong(),true) {}
        }
        assertEquals(listOf(window),target.writes)
        assertTrue(target.comparisons.isEmpty())
    }

    @Test fun onlyQualifiedLargeRawSourcesSelectTheLongWindow() {
        for (limit in listOf(batch,window)) {
            val target = Target(limit)
            assertEquals(batch,target.verificationWindow(batch,0))
            assertEquals(batch,target.verificationWindow(batch,8L*1048576-1))
            assertEquals(limit,target.verificationWindow(batch,8L*1048576))
            val image = ByteArray(4*window+17)
            val result = RawImageWriter(target,batch).writeAndVerify(
                { image.inputStream() },image.size.toLong(),true) {}
            assertTrue(result!!.matched)
            assertEquals(List(16) { batch }+4096,target.writes)
            assertEquals(List((image.size-17)/limit) { limit }+4096,target.comparisons)
        }
    }

    @Test fun compressedInputKeepsTheSmallWindowEvenIfDecodedLengthIsLarge() {
        val target = Target(window)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip ->
            val zeros = ByteArray(batch)
            repeat(16) { gzip.write(zeros) }
        }
        val compressed = out.toByteArray()
        val result = RawImageWriter(target,batch).writeAndVerify(
            { compressed.inputStream() },compressed.size.toLong(),true) {}
        assertTrue(result!!.matched)
        assertEquals(List(16) { batch },target.writes)
        assertEquals(target.writes,target.comparisons)
    }

    @Test fun finalPassChecksAbsoluteOffsetsAndRejectsAnInvalidResult() {
        val target = Target(window)
        val image = ByteArray(4*window+7)
        target.mismatch = 2L*window+batch+1
        val result = BlockDeviceVerifier(target,batch).verifyPossiblyCompressed(
            image.inputStream(),image.size.toLong()) {}
        assertFalse(result.matched)
        assertEquals(target.mismatch,result.mismatchOffset)
        assertEquals(List(3) { window },target.comparisons)
        target.invalid = true
        assertThrows(IOException::class.java) {
            BlockDeviceVerifier(target,batch).verifyPossiblyCompressed(
                image.inputStream(),image.size.toLong()) {}
        }
        assertTrue(target.writes.isEmpty())
    }

    @Test fun aRejectedVerificationPlanDoesNotTouchTheDestination() {
        val target = Target(window).apply { failPlanning = true }
        val failure = assertThrows(IOException::class.java) {
            RawImageWriter(target,batch).writeAndVerify(
                { ByteArray(batch).inputStream() }, 4L*window, true) {}
        }
        assertEquals("No verification buffer available", failure.message)
        assertTrue(target.writes.isEmpty())
        assertTrue(target.comparisons.isEmpty())
    }

    @Test fun unknownRawLengthKeepsTheStandardWindowAcrossReopen() {
        val target = Target(window)
        val image = ByteArray(4*window+11)
        val result = RawImageWriter(target,batch).writeAndVerify({ image.inputStream() },0L,true) {}
        assertTrue(result!!.matched)
        assertEquals(image.size.toLong(),result.checkedBytes)
        assertEquals(List(16) { batch }+4096,target.writes)
        assertEquals(target.writes,target.comparisons)
    }
}
