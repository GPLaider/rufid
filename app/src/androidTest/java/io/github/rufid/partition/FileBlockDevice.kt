package io.github.rufid.partition

import io.github.rufid.core.SeekableBlockDevice
import java.io.RandomAccessFile

internal class FileBlockDevice(file: java.io.File, override val sizeBytes: Long) : SeekableBlockDevice {
    override val blockSize: Int = 512
    private val file = RandomAccessFile(file, "rw").also { it.setLength(sizeBytes) }

    override fun seek(byteOffset: Long) = file.seek(byteOffset)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = file.read(buffer, offset, length)

    override fun write(buffer: ByteArray, offset: Int, length: Int) = file.write(buffer, offset, length)

    override fun flush() = file.fd.sync()

    override fun close() = file.close()
}
