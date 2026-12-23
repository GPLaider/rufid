package io.github.rufid.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * A truncated second member must not turn into a successful image of just the first.
 * Consume headers and trailers explicitly, including when available() always returns zero.
 * The caller owns the source and this decoder owns only its inflater.
 */
internal class GzipImageInput(
    private val source: InputStream,
    private val rawSize: Long,
    private val token: CancellationToken,
) : InputStream() {
    private val inflater = Inflater(true)
    private val crc = CRC32()
    private val input = ByteArray(65536)
    private val single = ByteArray(1)
    private var index = 0
    private var limit = 0
    private var received = 0L
    private var inMember = false
    private var eof = false
    private var closed = false

    private fun refill(): Boolean {
        if (index < limit) return true
        token.throwIfCancelled()
        val size = source.read(input, 0, input.size)
        if (size == -1) {
            if (rawSize > 0 && rawSize != received) throw EOFException("Compressed image length changed")
            return false
        }
        if (size !in 1..input.size) throw IOException("Invalid gzip input count $size")
        if (rawSize > 0 && size > rawSize - received) throw IOException("Compressed image exceeds declared length")
        received += size
        index = 0
        limit = size
        return true
    }

    private fun octet(): Int {
        if (!refill()) throw EOFException("Truncated gzip member")
        return input[index++].toInt() and 255
    }

    private fun little32(): Long {
        var value = 0L
        for (shift in 0..24 step 8) value = value or (octet().toLong() shl shift)
        return value
    }

    private fun beginMember() {
        crc.reset()
        fun header(): Int = octet().also { crc.update(it) }
        if (header() != 31 || header() != 139 || header() != 8) throw IOException("Invalid gzip member")
        val flags = header()
        if (flags and 224 != 0) throw IOException("Reserved gzip flags")
        repeat(6) { header() }
        if (flags and 4 != 0) {
            val extra = header() or (header() shl 8)
            repeat(extra) { header() }
        }
        if (flags and 8 != 0) while (header() != 0) { /* consume through NUL */ }
        if (flags and 16 != 0) while (header() != 0) { /* consume through NUL */ }
        if (flags and 2 != 0 && (octet() or (octet() shl 8)) != (crc.value.toInt() and 65535)) {
            throw IOException("Gzip header checksum mismatch")
        }
        crc.reset()
        inflater.reset()
        inMember = true
    }

    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("Gzip decoder closed")
        if (off < 0 || len < 0 || off > buffer.size - len) throw IndexOutOfBoundsException()
        if (len == 0) return 0
        while (!eof) {
            token.throwIfCancelled()
            if (!inMember) beginMember()
            if (inflater.needsInput()) {
                if (!refill()) throw EOFException("Truncated deflate stream")
                inflater.setInput(input, index, limit - index)
            }
            val before = index
            val n = try {
                inflater.inflate(buffer, off, len)
            } catch (failure: DataFormatException) {
                throw IOException("Invalid compressed image", failure)
            }
            index = limit - inflater.remaining
            if (n > 0) crc.update(buffer, off, n)
            if (inflater.finished()) {
                if (little32() != crc.value) throw IOException("Gzip checksum mismatch")
                if (little32() != (inflater.bytesWritten and 0xffff_ffffL)) throw IOException("Gzip length mismatch")
                inMember = false
                eof = !refill()
                // Reject trailing junk before handing the last decoded bytes to a writer.
                if (!eof) beginMember()
            } else if (inflater.needsDictionary() || (n == 0 && index == before)) {
                throw IOException("Invalid deflate stream")
            }
            if (n > 0) return n
        }
        return -1
    }

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

    override fun close() {
        if (!closed) {
            closed = true
            inflater.end()
        }
    }
}
