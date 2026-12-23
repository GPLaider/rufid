package io.github.rufid.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.IdentityHashMap
import org.junit.Assert.*
import org.junit.Test

private const val PAGE = 8388608

class PagedReadbackTest {
    private class Target(val image: ByteArray, override val blockSize: Int=4096) : ReadbackTarget {
        override val comparisonLimitBytes = PAGE*3
        override val verifiedWriteLimitBytes = PAGE
        override val sizeBytes = 64L*1048576
        override val pagedReadback = true
        private var at = 0
        var fault = ""
        var reads = 0
        var writes = 0
        var positionOfFault = -1
        val lengths = mutableListOf<Int>()
        val buffers = Collections.newSetFromMap(IdentityHashMap<ByteArray,Boolean>())
        var interrupt: () -> Unit = {}
        override fun seek(byteOffset: Long) { check(byteOffset==0L);at=0 }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("Unexpected fallback")
        override fun close() = Unit
        override fun flush() = Unit
        private fun compareData(data: ByteArray, n: Int): Int {
            check(data.size==PAGE)
            buffers.add(data)
            val count=minOf(image.size-at,n)
            check(count>0 && n-count<blockSize)
            check(java.util.Arrays.equals(data,0,count,image,at,at+count))
            for (i in count until n) check(data[i]==0.toByte())
            val bad=(positionOfFault-at).takeIf { it in 0 until n } ?: -1
            at+=n
            return bad
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            check(length in 1..PAGE && offset==0 && length % blockSize==0)
            compareData(buffer,length)
            writes++
        }
        override fun compare(expected: ByteArray, offset: Int, length: Int): Int {
            check(offset==0 && length<=PAGE)
            lengths.add(length)
            reads++
            return compareData(expected,length)
        }
        override fun comparePages(first: ByteArray, length: Int, next: () -> ByteArray): Int {
            check(length in PAGE+1..3*PAGE && length%blockSize==0)
            lengths.add(length)
            var done=0
            while (done<length) {
                val data=if (done==0) first else next()
                val n=minOf(length-done,PAGE)
                val diff=compareData(data,n)
                reads++
                if (diff>=0) return done+diff
                done+=n
                if (done==PAGE) {
                    interrupt()
                    if (fault=="early") return -1
                    if (fault=="unknown") return done
                }
            }
            if (fault=="extra") next()
            if (fault=="outside") return length
            return -1
        }
    }

    private fun bytes(n: Int) = ByteArray(n).also { java.util.Random(13910).nextBytes(it) }
    private fun run(target: Target, expected: Int=target.image.size, token: CancellationToken=CancellationToken.None,
                    progress: (Progress) -> Unit = {}, open: () -> InputStream): VerifyResult {
        return checkNotNull(RawImageWriter(target,PAGE).writeAndVerify(open,expected.toLong(),true,token,progress))
    }

    @Test fun twoFileBuffersOrOneMemoryBufferSufficeAcrossBothPasses() {
        val data=bytes(PAGE*4+37)
        val file=File.createTempFile("rufid-pages",".img")
        try {
            file.writeBytes(data)
            for (ahead in listOf(false,true)) {
                val target=Target(data)
                val progress=mutableListOf<Long>()
                var opened=0
                val result=run(target,progress={if (it.phase==Progress.Phase.Verifying) progress.add(it.bytesDone)}) {
                    opened++
                    if (ahead) file.inputStream() else data.inputStream()
                }
                assertEquals(2,opened)
                assertEquals(VerifyResult(true,data.size.toLong()),result)
                assertEquals(5,target.writes)
                assertEquals(5,target.reads)
                assertEquals(listOf(3*PAGE,PAGE+4096),target.lengths)
                assertEquals(listOf(3L*PAGE,data.size.toLong()),progress)
                assertEquals(if (ahead) 2 else 1,target.buffers.size)
            }
        } finally { file.delete() }
    }

    @Test fun independentSourceMustRemainExactOnEveryPage() {
        val data=bytes(PAGE*3+33)
        for (offset in listOf(PAGE,2*PAGE,data.size-1,data.size+1)) {
            val t=Target(data,512)
            var opens=0
            assertThrows(IOException::class.java) {
                run(t) { if (++opens==1) data.inputStream() else data.copyOf(offset).inputStream() }
            }
            assertEquals(2,opens)
            assertEquals(4,t.writes)
        }
    }

    @Test fun mismatchAndZeroPaddingKeepTheirExactImageOffsets() {
        val data=bytes(PAGE*4+1)
        for (at in listOf(0,PAGE-1,PAGE,2*PAGE,3*PAGE-1,3*PAGE,4*PAGE,data.size,data.size+4094)) {
            val t=Target(data)
            t.positionOfFault=at
            val result=run(t){data.inputStream()}
            assertEquals(VerifyResult(false,minOf(data.size,at).toLong(),at.toLong()),result)
            assertEquals(5,t.writes)
        }
    }

    @Test fun aClaimedSuccessCannotSkipSourcePagesAndNoExtraPageMayBeRequested() {
        val data=bytes(PAGE*3)
        for (what in listOf("early","unknown","outside","extra")) {
            val t=Target(data)
            t.fault=what
            val failure=runCatching { run(t) { data.inputStream() } }.exceptionOrNull()
            assertTrue(if (what=="extra") failure is IllegalStateException else failure is IOException)
        }
    }

    @Test fun cancellationBetweenTwoPagesNeverReportsGroupSuccess() {
        val data=bytes(PAGE*3)
        val target=Target(data)
        val t=CancellationToken.active()
        target.interrupt={t.cancel()}
        assertThrows(OperationCancelledException::class.java) {
            run(target,token=t,progress={check(it.phase!=Progress.Phase.Verifying)}) { ByteArrayInputStream(data) }
        }
        assertEquals(1,target.reads)
        assertEquals(3,target.writes)
    }
}
