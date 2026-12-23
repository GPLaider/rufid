package io.github.rufid.core

import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream

/** A document provider may deliver even the two-byte header in separate reads. */
internal fun InputStream.readImageChunk(
    buffer: ByteArray,
    limit: Int,
    token: CancellationToken,
    offset: Int = 0,
): Int {
    require(limit >= 0 && offset in 0..buffer.size - limit)
    var n = 0
    while (n < limit) {
        token.throwIfCancelled()
        val count = read(buffer, offset + n, limit - n)
        if (count == -1) break
        if (count !in 1..(limit - n)) throw IOException("Invalid image read count $count")
        n += count
    }
    token.throwIfCancelled()
    return n
}

internal inline fun <T> withDecodedImage(
    input: InputStream,
    rawSize: Long,
    token: CancellationToken,
    consume: (InputStream, Long) -> T,
): T {
    require(rawSize >= 0L) { "Image length cannot be negative" }
    val peek = PushbackInputStream(input, 2)
    val header = ByteArray(2)
    val count = peek.readImageChunk(header, header.size, token)
    if (count > 0) peek.unread(header, 0, count)
    return if (count == 2 && RawImageWriter.isGzipHeader(header)) {
        GzipImageInput(peek, rawSize, token).use { consume(it, 0L) }
    } else {
        consume(peek, rawSize)
    }
}
