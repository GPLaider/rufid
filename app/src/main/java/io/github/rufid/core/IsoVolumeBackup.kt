package io.github.rufid.core

import java.io.IOException

class UnsupportedIsoVolumeException(message: String) : IOException(message)

/** Read-only ISO 9660 volume probe for sizing a block-device backup. */
object IsoVolumeBackup {
    private const val SECTOR_SIZE = 2048
    private const val FIRST_DESCRIPTOR_SECTOR = 16L
    private const val MAX_DESCRIPTORS = 128
    private const val MBR_SECTOR_SIZE = 512L
    private const val READ_CHUNK_BYTES = 64 * 1024
    private const val MAX_BLOCK_SIZE = READ_CHUNK_BYTES
    private const val MAX_METADATA_READ_BYTES = READ_CHUNK_BYTES
    private const val GPT_HEADER_MIN_BYTES = 92L
    private const val MAX_GPT_ENTRIES = 4096L
    private const val MAX_GPT_ENTRY_SIZE = 4096L
    private const val MAX_GPT_ENTRY_BYTES = READ_CHUNK_BYTES.toLong()

    fun probe(device: SeekableBlockDevice, token: CancellationToken = CancellationToken.None): Long {
        token.throwIfCancelled()
        val deviceSize = device.sizeBytes
        if (deviceSize < (FIRST_DESCRIPTOR_SECTOR + 1) * SECTOR_SIZE) {
            throw UnsupportedIsoVolumeException("ISO volume descriptor area is truncated.")
        }

        var sector = FIRST_DESCRIPTOR_SECTOR
        var seen = 0
        var primary: ByteArray? = null
        var supplementary: ByteArray? = null
        var terminatorSector: Long? = null
        while (seen < MAX_DESCRIPTORS) {
            token.throwIfCancelled()
            val offset = sector * SECTOR_SIZE
            if (offset > deviceSize - SECTOR_SIZE) {
                throw UnsupportedIsoVolumeException("ISO volume descriptor sequence is truncated at sector $sector.")
            }
            val descriptor = readAt(device, offset, SECTOR_SIZE, token)
            if (!descriptor.isDescriptorHeader()) {
                throw UnsupportedIsoVolumeException("Invalid ISO volume descriptor header at sector $sector.")
            }
            when (descriptor.u8(0)) {
                0 -> Unit
                1 -> {
                    if (primary != null) {
                        throw UnsupportedIsoVolumeException("Multiple ISO primary volume descriptors.")
                    }
                    primary = descriptor
                }
                2 -> {
                    if (supplementary != null) {
                        throw UnsupportedIsoVolumeException("Multiple ISO supplementary volume descriptors.")
                    }
                    supplementary = descriptor
                }
                255 -> {
                    terminatorSector = sector
                    break
                }
                else -> throw UnsupportedIsoVolumeException(
                    "Unsupported ISO volume descriptor type ${descriptor.u8(0)} at sector $sector.",
                )
            }
            sector++
            seen++
        }
        val endSector = terminatorSector
            ?: throw UnsupportedIsoVolumeException("ISO volume descriptor sequence has no terminator within $MAX_DESCRIPTORS descriptors.")
        val pvd = primary ?: throw UnsupportedIsoVolumeException("ISO has no primary volume descriptor.")

        val volumeBlocksLe = pvd.readLeUInt(80)
        val volumeBlocksBe = pvd.u32Be(84)
        if (volumeBlocksLe == 0L || volumeBlocksLe != volumeBlocksBe) {
            throw UnsupportedIsoVolumeException("Invalid or mismatched ISO volume space size.")
        }
        val blockSizeLe = pvd.readLeUShort(128)
        val blockSizeBe = pvd.u16Be(130)
        if (blockSizeLe != SECTOR_SIZE || blockSizeBe != SECTOR_SIZE) {
            throw UnsupportedIsoVolumeException("Unsupported ISO logical block size: LE=$blockSizeLe BE=$blockSizeBe.")
        }
        val volumeBytes = volumeBlocksLe * SECTOR_SIZE.toLong()
        if (endSector >= volumeBlocksLe) {
            throw UnsupportedIsoVolumeException("ISO volume descriptor sequence lies outside the declared volume.")
        }
        if (volumeBytes > deviceSize) {
            throw UnsupportedIsoVolumeException("ISO declared volume extends beyond the device: declared=$volumeBytes device=$deviceSize.")
        }

        validateRootDirectory(pvd, volumeBlocksLe, volumeBytes, endSector)
        supplementary?.let { svd ->
            validateSupplementary(svd, volumeBlocksLe, volumeBytes, endSector)
        }
        rejectHybridBeyond(device, volumeBytes, token)
        token.throwIfCancelled()
        return volumeBytes
    }

    private fun validateSupplementary(
        supplementary: ByteArray,
        expectedVolumeBlocks: Long,
        expectedVolumeBytes: Long,
        terminatorSector: Long,
    ) {
        val volumeBlocksLe = supplementary.readLeUInt(80)
        val volumeBlocksBe = supplementary.u32Be(84)
        if (volumeBlocksLe != expectedVolumeBlocks || volumeBlocksBe != expectedVolumeBlocks) {
            throw UnsupportedIsoVolumeException(
                "ISO supplementary volume space size does not match the primary descriptor.",
            )
        }
        val blockSizeLe = supplementary.readLeUShort(128)
        val blockSizeBe = supplementary.u16Be(130)
        if (blockSizeLe != SECTOR_SIZE || blockSizeBe != SECTOR_SIZE) {
            throw UnsupportedIsoVolumeException(
                "Unsupported ISO supplementary logical block size: LE=$blockSizeLe BE=$blockSizeBe.",
            )
        }
        validateRootDirectory(supplementary, expectedVolumeBlocks, expectedVolumeBytes, terminatorSector)
    }

    private fun validateRootDirectory(
        pvd: ByteArray,
        volumeBlocks: Long,
        volumeBytes: Long,
        terminatorSector: Long,
    ) {
        val root = 156
        val recordLength = pvd.u8(root)
        if (recordLength < 34 || recordLength > SECTOR_SIZE - root || recordLength % 2 != 0) {
            throw UnsupportedIsoVolumeException("Invalid ISO root directory record length $recordLength.")
        }
        if (pvd.u8(root + 1) != 0) {
            throw UnsupportedIsoVolumeException("ISO root directory has an extended attribute record.")
        }
        val flags = pvd.u8(root + 25)
        if (flags and 0x02 == 0) {
            throw UnsupportedIsoVolumeException("ISO root record does not describe a directory.")
        }
        if (pvd.u8(root + 32) != 1 || pvd.u8(root + 33) != 0) {
            throw UnsupportedIsoVolumeException("ISO root directory record has an invalid file identifier.")
        }
        val extentLe = pvd.readLeUInt(root + 2)
        val extentBe = pvd.u32Be(root + 6)
        val sizeLe = pvd.readLeUInt(root + 10)
        val sizeBe = pvd.u32Be(root + 14)
        if (extentLe != extentBe || sizeLe != sizeBe) {
            throw UnsupportedIsoVolumeException("ISO root directory record has mismatched endian fields.")
        }
        if (extentLe >= volumeBlocks) {
            throw UnsupportedIsoVolumeException("ISO root directory extent $extentLe lies outside the declared volume.")
        }
        if (sizeLe == 0L) {
            throw UnsupportedIsoVolumeException("ISO root directory has zero length.")
        }
        val extentBytes = extentLe * SECTOR_SIZE.toLong()
        if (extentBytes + sizeLe > volumeBytes) {
            throw UnsupportedIsoVolumeException("ISO root directory extends beyond the declared volume.")
        }
        if (extentLe <= terminatorSector) {
            throw UnsupportedIsoVolumeException("ISO root directory overlaps the volume descriptor sequence.")
        }
    }

    private fun rejectHybridBeyond(device: SeekableBlockDevice, volumeBytes: Long, token: CancellationToken) {
        val mbr = readAt(device, 0, MBR_SECTOR_SIZE.toInt(), token)
        var protectiveGpt = false
        if (mbr.u8(510) == 0x55 && mbr.u8(511) == 0xaa) {
            for (slot in 0 until 4) {
                val entry = 446 + slot * 16
                val type = mbr.u8(entry + 4)
                val start = mbr.readLeUInt(entry + 8)
                val count = mbr.readLeUInt(entry + 12)
                if (type == 0 || count == 0L) continue
                if (type == 0xEE) protectiveGpt = true
                if (start > Long.MAX_VALUE / MBR_SECTOR_SIZE ||
                    start + count > Long.MAX_VALUE / MBR_SECTOR_SIZE
                ) {
                    throw UnsupportedIsoVolumeException("Invalid hybrid ISO partition bounds.")
                }
                if (start * MBR_SECTOR_SIZE >= volumeBytes ||
                    (start + count) * MBR_SECTOR_SIZE > volumeBytes
                ) {
                    throw UnsupportedIsoVolumeException(
                        "Hybrid ISO partition ${slot + 1} extends beyond the declared ISO volume.",
                    )
                }
            }
        }

        val header = readAt(device, MBR_SECTOR_SIZE, MBR_SECTOR_SIZE.toInt(), token)
        val hasGptHeader = header.asciiEquals(0, "EFI PART")
        if (!protectiveGpt && !hasGptHeader) return
        if (!hasGptHeader) {
            throw UnsupportedIsoVolumeException("Protective MBR does not have a valid GPT header.")
        }
        validateGpt(device, header, volumeBytes, token)
    }

    private fun validateGpt(
        device: SeekableBlockDevice,
        header: ByteArray,
        volumeBytes: Long,
        token: CancellationToken,
    ) {
        val headerSize = header.readLeUInt(12)
        if (headerSize < GPT_HEADER_MIN_BYTES || headerSize > MBR_SECTOR_SIZE) {
            throw UnsupportedIsoVolumeException("Unsupported GPT header size $headerSize.")
        }
        val currentLba = header.u64Le(24)
            ?: throw UnsupportedIsoVolumeException("Invalid GPT header LBA.")
        if (currentLba != 1L) {
            throw UnsupportedIsoVolumeException("GPT header is not at primary LBA 1.")
        }
        val backupLba = header.u64Le(32)
            ?: throw UnsupportedIsoVolumeException("Invalid GPT backup header LBA.")
        if (backupLba <= currentLba || backupLba > Long.MAX_VALUE / MBR_SECTOR_SIZE - 1) {
            throw UnsupportedIsoVolumeException("Invalid GPT backup header LBA $backupLba.")
        }
        if ((backupLba + 1) * MBR_SECTOR_SIZE > volumeBytes) {
            throw UnsupportedIsoVolumeException("GPT backup header lies beyond the declared ISO volume.")
        }
        val entriesLba = header.u64Le(72)
            ?: throw UnsupportedIsoVolumeException("Invalid GPT partition array location.")
        if (entriesLba <= currentLba || entriesLba > Long.MAX_VALUE / MBR_SECTOR_SIZE) {
            throw UnsupportedIsoVolumeException("Invalid GPT partition array location $entriesLba.")
        }
        val entryCount = header.readLeUInt(80)
        val entrySize = header.readLeUInt(84)
        if (entryCount == 0L) {
            throw UnsupportedIsoVolumeException("GPT partition array is empty.")
        }
        if (entryCount > MAX_GPT_ENTRIES || entrySize < 128L || entrySize > MAX_GPT_ENTRY_SIZE) {
            throw UnsupportedIsoVolumeException("Unsupported GPT partition array dimensions.")
        }
        val arrayBytes = entryCount * entrySize
        if (arrayBytes > MAX_GPT_ENTRY_BYTES) {
            throw UnsupportedIsoVolumeException("Unsupported GPT partition array size.")
        }
        val arrayOffset = entriesLba * MBR_SECTOR_SIZE
        if (arrayBytes > volumeBytes || arrayOffset > volumeBytes - arrayBytes) {
            throw UnsupportedIsoVolumeException("GPT partition array extends beyond the declared ISO volume.")
        }
        val entries = readAt(device, arrayOffset, arrayBytes.toInt(), token)
        val entryBytes = entrySize.toInt()
        for (index in 0 until entryCount.toInt()) {
            val base = index * entryBytes
            var used = false
            for (byteIndex in 0 until 16) {
                if (entries[base + byteIndex].toInt() != 0) {
                    used = true
                    break
                }
            }
            if (!used) continue
            val startLba = entries.u64Le(base + 32)
            val endLba = entries.u64Le(base + 40)
            if (startLba == null || endLba == null || startLba > endLba ||
                startLba > Long.MAX_VALUE / MBR_SECTOR_SIZE ||
                endLba > Long.MAX_VALUE / MBR_SECTOR_SIZE - 1
            ) {
                throw UnsupportedIsoVolumeException("Invalid GPT partition bounds.")
            }
            val startBytes = startLba * MBR_SECTOR_SIZE
            val endBytes = (endLba + 1) * MBR_SECTOR_SIZE
            if (startBytes >= volumeBytes || endBytes > volumeBytes) {
                throw UnsupportedIsoVolumeException("Hybrid ISO GPT partition extends beyond the declared ISO volume.")
            }
        }
    }

    private fun readAt(
        device: SeekableBlockDevice,
        offset: Long,
        length: Int,
        token: CancellationToken,
    ): ByteArray {
        val block = device.blockSize.toLong()
        if (block <= 0L || block > MAX_BLOCK_SIZE) {
            throw IOException("Invalid block device sector size: ${device.blockSize}.")
        }
        if (offset < 0L || length < 0 || length > MAX_METADATA_READ_BYTES ||
            offset > Long.MAX_VALUE - length
        ) {
            throw IOException("Invalid read range offset=$offset length=$length.")
        }
        if (length == 0) return ByteArray(0)
        val end = offset + length
        val deviceSize = device.sizeBytes
        if (end > deviceSize) {
            throw UnsupportedIsoVolumeException("ISO metadata is truncated at offset $offset.")
        }
        val alignedStart = offset - (offset % block)
        val remainder = end % block
        val alignedEnd = if (remainder == 0L) end else {
            val padding = block - remainder
            if (end > Long.MAX_VALUE - padding) throw UnsupportedIsoVolumeException("ISO metadata offset overflow.")
            end + padding
        }
        if (alignedEnd > deviceSize) {
            throw UnsupportedIsoVolumeException("ISO metadata is truncated at offset $offset.")
        }

        val result = ByteArray(length)
        val blocksPerChunk = READ_CHUNK_BYTES.toLong() / block
        val chunkBytes = minOf(blocksPerChunk * block, alignedEnd - alignedStart).toInt()
        val scratch = ByteArray(chunkBytes)
        var cursor = alignedStart
        while (cursor < alignedEnd) {
            token.throwIfCancelled()
            val readLength = minOf(chunkBytes.toLong(), alignedEnd - cursor).toInt()
            device.seek(cursor)
            val read = device.read(scratch, 0, readLength)
            if (read != readLength) {
                throw IOException("Short ISO metadata read at $cursor: expected=$readLength actual=$read.")
            }
            token.throwIfCancelled()
            val copyStart = maxOf(cursor, offset)
            val copyEnd = minOf(cursor + readLength, end)
            if (copyStart < copyEnd) {
                scratch.copyInto(
                    result,
                    destinationOffset = (copyStart - offset).toInt(),
                    startIndex = (copyStart - cursor).toInt(),
                    endIndex = (copyEnd - cursor).toInt(),
                )
            }
            cursor += readLength
        }
        return result
    }

    private fun ByteArray.isDescriptorHeader(): Boolean =
        size >= 2048 &&
            this[1] == 'C'.code.toByte() &&
            this[2] == 'D'.code.toByte() &&
            this[3] == '0'.code.toByte() &&
            this[4] == '0'.code.toByte() &&
            this[5] == '1'.code.toByte() &&
            this[6].toInt() == 1

    private fun ByteArray.asciiEquals(offset: Int, expected: String): Boolean {
        if (offset < 0 || offset + expected.length > size) return false
        for (index in expected.indices) {
            if (u8(offset + index) != expected[index].code) return false
        }
        return true
    }

    private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xff

    private fun ByteArray.u16Be(offset: Int): Int =
        (u8(offset) shl 8) or u8(offset + 1)

    private fun ByteArray.u32Be(offset: Int): Long =
        (u8(offset).toLong() shl 24) or
            (u8(offset + 1).toLong() shl 16) or
            (u8(offset + 2).toLong() shl 8) or
            u8(offset + 3).toLong()

    private fun ByteArray.u64Le(offset: Int): Long? {
        val value = readLeULong(offset)
        return if (value < 0L) null else value
    }
}
