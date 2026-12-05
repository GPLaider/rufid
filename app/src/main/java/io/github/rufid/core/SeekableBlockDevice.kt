package io.github.rufid.core

import java.io.Closeable

interface SeekableBlockDevice : Closeable {
    val blockSize: Int
    val sizeBytes: Long

    fun seek(byteOffset: Long)
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
    fun write(buffer: ByteArray, offset: Int, length: Int)
    fun flush()
    override fun close()
}

