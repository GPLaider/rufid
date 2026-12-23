package io.github.rufid.core

import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Pipes and unknown content providers must retain sequential consumption. */
internal fun InputStream.supportsReadAhead(): Boolean =
    this is FileInputStream && runCatching { channel.size() > 0 }.getOrDefault(false)

/**
 * Reuse the same bounded source buffers for writing and the independent second pass.
 * The caller owns the stream and all disk I/O. Only a regular file (or its decoder)
 * can have a single source read in flight during the caller's USB operation.
 */
internal class ImagePass(
    val size: Int, reserveSpare: Boolean = false,
    private val pageAllocator: ((Int) -> ByteBuffer)? = null,
) {
    init { require(size > 0) }

    private val pages = pageAllocator?.let { ArrayList<ByteBuffer>(2) }
    val hasViews get() = pages != null
    private val primary = allocate()
    private var spare: ByteArray? = if (reserveSpare) allocate() else null

    private fun allocate(): ByteArray {
        val page = pageAllocator?.invoke(size) ?: return ByteArray(size)
        require(page.hasArray() && !page.isReadOnly && page.position() == 0 &&
            page.limit() == size && page.capacity() == size)
        val bytes = page.array()
        require(page.arrayOffset() in 0..bytes.size - size)
        val pool = checkNotNull(pages)
        require(pool.size < 2 && pool.none { it.array() === bytes })
        pool.add(page)
        return bytes
    }

    fun view(buffer: ByteArray): ByteBuffer? {
        val pool = pages ?: return null
        for (i in pool.indices) {
            val page = pool[i]
            if (page.array() === buffer) {
                check(page.position() == 0 && page.limit() == size)
                return page
            }
        }
        error("Unknown image buffer")
    }

    fun startAt(buffer: ByteArray): Int = view(buffer)?.arrayOffset() ?: 0

    /** Returning false stops after this batch. Every visit receives fresh source bytes. */
    fun consume(
        input: InputStream, known: Long, token: CancellationToken, readAhead: Boolean,
        visit: (buffer: ByteArray, count: Int, start: Long) -> Boolean,
    ): Long = withPages(input, known, token, readAhead) { next ->
        var total = 0L
        while (true) {
            val page = next() ?: break
            total = page.start + page.count
            if (!visit(page.data, page.count, page.start)) break
        }
        total
    }

    class Page(val data: ByteArray, val count: Int, val start: Long)

    /** One owner. The most recent page may be overwritten on the next call. */
    fun <T> withPages(
        input: InputStream, known: Long, token: CancellationToken, readAhead: Boolean,
        process: (next: () -> Page?) -> T,
    ): T {
        require(known >= 0L)

        fun fill(buffer: ByteArray, start: Long): Int {
            val remaining = known - start
            val wanted = if (known == 0L) size else minOf(remaining, size.toLong()).toInt()
            val n = input.readImageChunk(buffer, wanted, token, startAt(buffer))
            if (known > 0) {
                if (n != wanted) throw IOException("Image ended at byte ${start + n}, expected $known")
                if (n.toLong() == remaining && input.read() != -1) {
                    throw IOException("Input exceeded expected image size of $known bytes")
                }
            }
            return n
        }

        var current = primary
        var start = 0L
        var reader: java.util.concurrent.ExecutorService? = null
        var pending: Future<Int>? = null
        var ended = false
        fun page(): Page? {
            if (ended) return null
            token.throwIfCancelled()
            val count = pending?.awaitRead() ?: fill(current, start)
            token.throwIfCancelled()
            if (count == 0) {
                ended = true
                return null
            }
            if (count > Long.MAX_VALUE - start) throw IOException("Image length overflow")
            val result = Page(current, count, start)
            val next = start + count
            ended = count < size || next == known
            if (!ended && readAhead) {
                val destination = if (current !== primary) primary else spare ?: allocate().also { spare = it }
                val worker = reader ?: Executors.newSingleThreadExecutor { task ->
                    Thread(task, "rufid-image-reader")
                }.also { reader = it }
                pending = worker.submit<Int> { fill(destination, next) }
                current = destination
            }
            start = next
            return result
        }
        try {
            return process(::page)
        } finally {
            // No user callback, close or buffer reuse may race the final source read.
            reader?.let { worker ->
                worker.shutdown()
                var interrupted = false
                while (!worker.isTerminated) {
                    try {
                        worker.awaitTermination(1, TimeUnit.DAYS)
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }

    private fun Future<Int>.awaitRead(): Int = try {
        get()
    } catch (error: ExecutionException) {
        throw error.cause ?: error
    } catch (error: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("Image read interrupted").also { it.initCause(error) }
    }
}
