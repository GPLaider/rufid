package io.github.rufid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSizeLabelTest {
    @Test fun preservesExactByteCountsForRoundedLabels() {
        for (mib in listOf(8L, 24L, 1024L, 2048L, 4096L)) {
            val limit = mib shl 20
            val labels = (limit - 1..limit + 1).map { bytes ->
                ByteFormatter.imageSize(bytes).also { assertTrue(it.endsWith("$bytes bytes")) }
            }
            assertEquals(3, labels.distinct().size)
        }
        assertTrue(ByteFormatter.imageSize(Long.MAX_VALUE).contains(Long.MAX_VALUE.toString()))
        assertEquals("Unknown size", ByteFormatter.imageSize(-1))
        assertEquals("0 B", ByteFormatter.imageSize(0))
    }

    @Test fun eligibilityUsesExactBytesOnly() {
        for (direct in listOf(true, false)) {
            val limit = (if (direct) 24L else 8L) shl 20
            fun issue(size: Long) = ByteFormatter.imageSizeIssue(size, direct, largeWrites = true)
            assertTrue(checkNotNull(issue(-1)).contains("did not report a size"))
            assertTrue(checkNotNull(issue(0)).endsWith("$limit bytes short."))
            assertTrue(checkNotNull(issue(limit - 1)).endsWith("1 byte short."))
            assertTrue(checkNotNull(issue(limit - 2)).endsWith("2 bytes short."))
            assertNull(issue(limit))
            assertNull(issue(limit + 1))
            assertNull(issue(Long.MAX_VALUE))
        }
        assertNull(ByteFormatter.imageSizeIssue(-1, direct = false, largeWrites = false))
        assertNull(ByteFormatter.imageSizeIssue(1, direct = false, largeWrites = false))
    }
}
