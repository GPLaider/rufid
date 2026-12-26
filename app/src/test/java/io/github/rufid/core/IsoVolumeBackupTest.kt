package io.github.rufid.core

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IsoVolumeBackupTest {

    @Test
    fun probesValidIsoWithBootDescriptorAndNeverWritesOrFlushesDevice() {
        val image = buildIso(volumeSectors = 40, bootDescriptor = true)
        val device = ReadOnlyDevice(image)

        val bytes = IsoVolumeBackup.probe(device)

        assertEquals(40L * 2048L, bytes)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun probesFourKBlockDeviceWithNonalignedDeclaredEndAndTrailingBytes() {
        val declaredSectors = 33
        val declaredBytes = declaredSectors * 2048L
        val deviceBytes = 40 * 2048
        val backing = ByteArray(deviceBytes) { 0x5a }
        buildIso(volumeSectors = declaredSectors.toLong(), allocatedBytes = deviceBytes)
            .copyInto(backing, 0, 0, 20 * 2048)
        val device = ReadOnlyDevice(backing, sizeBytes = deviceBytes.toLong(), blockSize = 4096)

        val bytes = IsoVolumeBackup.probe(device)

        assertEquals(declaredBytes, bytes)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun probesVolumeLargerThanFourGiBWithSafeLongMath() {
        val volumeSectors = 2_200_000L
        val metadata = buildIso(volumeSectors = volumeSectors, allocatedBytes = 32 * 2048)
        val device = ReadOnlyDevice(
            metadata,
            sizeBytes = volumeSectors * 2048L,
            blockSize = 4096,
        )

        val bytes = IsoVolumeBackup.probe(device)

        assertEquals(4_505_600_000L, bytes)
        assertTrue(bytes > 4L * 1024L * 1024L * 1024L)
    }

    @Test
    fun acceptsHybridWhosePartitionStaysWithinDeclaredRegion() {
        val image = buildIso(volumeSectors = 40)
        putMbrPartition(image, type = 0x0c, startSector = 0, count = (40 * 2048 / 512).toLong())

        val bytes = IsoVolumeBackup.probe(ReadOnlyDevice(image))

        assertEquals(40L * 2048L, bytes)
    }

    @Test
    fun rejectsHybridPartitionExtendingBeyondDeclaredRegion() {
        val image = buildIso(volumeSectors = 40)
        putMbrPartition(image, type = 0x0c, startSector = 0, count = (40 * 2048 / 512 + 1).toLong())

        assertThrows(UnsupportedIsoVolumeException::class.java) {
            IsoVolumeBackup.probe(ReadOnlyDevice(image))
        }
    }

    @Test
    fun rejectsInvalidDescriptorHeadersTypesAndMissingTerminator() {
        val badMagic = buildIso(volumeSectors = 40)
        badMagic[16 * 2048 + 4] = 'X'.code.toByte()
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badMagic)) }

        val badVersion = buildIso(volumeSectors = 40)
        badVersion[16 * 2048 + 6] = 2
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badVersion)) }

        val unsupportedType = buildIso(volumeSectors = 40)
        unsupportedType[16 * 2048] = 3
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(unsupportedType)) }

        val noTerminator = ByteArray(160 * 2048)
        writeDescriptorHeader(noTerminator, 16 * 2048, 1)
        putBothEndianInt(noTerminator, 16 * 2048 + 80, 160)
        putBothEndianShort(noTerminator, 16 * 2048 + 128, 2048)
        writeRootRecord(noTerminator, 16 * 2048, extent = 20, size = 2048)
        for (sector in 17 until 16 + 128) {
            writeDescriptorHeader(noTerminator, sector * 2048, 0)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(noTerminator)) }
    }

    @Test
    fun rejectsMismatchedMirroredVolumeFieldsAndUnsupportedBlockSize() {
        val badMirror = buildIso(volumeSectors = 40)
        badMirror[16 * 2048 + 84] = 41
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badMirror)) }

        val badBlockSize = buildIso(volumeSectors = 40).also { image ->
            putBothEndianShort(image, 16 * 2048 + 128, 512)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badBlockSize)) }

        val mismatchedBlockSize = buildIso(volumeSectors = 40).also { image ->
            image[16 * 2048 + 131] = 0x01
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(mismatchedBlockSize)) }
    }

    @Test
    fun rejectsInvalidRootDirectoryRecordAndExtents() {
        val badExtentMirror = buildIso(volumeSectors = 40)
        badExtentMirror[16 * 2048 + 156 + 6] = 21
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badExtentMirror)) }

        val extentOutside = buildIso(volumeSectors = 40, rootSector = 40)
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(extentOutside)) }

        val rootTooLarge = buildIso(volumeSectors = 40, rootSector = 39, rootSize = 4096)
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(rootTooLarge)) }

        val rootOverlapsDescriptors = buildIso(volumeSectors = 40, rootSector = 16)
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(rootOverlapsDescriptors)) }

        val notDirectory = buildIso(volumeSectors = 40).also { image ->
            image[16 * 2048 + 156 + 25] = 0
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(notDirectory)) }

        val zeroRoot = buildIso(volumeSectors = 40).also { image ->
            putBothEndianInt(image, 16 * 2048 + 156 + 10, 0)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(zeroRoot)) }
    }

    @Test
    fun rejectsTruncatedDeviceOrSequenceOutsideDeclaredVolume() {
        val image = buildIso(volumeSectors = 40)
        val shortDevice = ReadOnlyDevice(image, sizeBytes = 18L * 2048L)
        assertUnsupported { IsoVolumeBackup.probe(shortDevice) }

        val tinyDevice = ReadOnlyDevice(ByteArray(8 * 1024))
        assertUnsupported { IsoVolumeBackup.probe(tinyDevice) }

        val terminatorOutsideVolume = buildIso(volumeSectors = 17)
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(terminatorOutsideVolume)) }
    }

    @Test
    fun acceptsPrimaryAndJolietSupplementaryDescriptor() {
        val image = buildIso(
            volumeSectors = 40,
            supplementary = true,
            supplementaryRootSector = 22,
        )

        val bytes = IsoVolumeBackup.probe(ReadOnlyDevice(image))

        assertEquals(40L * 2048L, bytes)
    }

    @Test
    fun rejectsInvalidSupplementaryDescriptorFieldsAndRoot() {
        val volumeMirror = buildIso(volumeSectors = 40, supplementary = true).also { image ->
            image[17 * 2048 + 84] = 41
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(volumeMirror)) }

        val volumeMismatch = buildIso(volumeSectors = 40, supplementary = true).also { image ->
            putBothEndianInt(image, 17 * 2048 + 80, 41)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(volumeMismatch)) }

        val blockSize = buildIso(volumeSectors = 40, supplementary = true).also { image ->
            putBothEndianShort(image, 17 * 2048 + 128, 512)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(blockSize)) }

        val blockMirror = buildIso(volumeSectors = 40, supplementary = true).also { image ->
            image[17 * 2048 + 131] = 1
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(blockMirror)) }

        val rootOutside = buildIso(
            volumeSectors = 40,
            supplementary = true,
            supplementaryRootSector = 40,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(rootOutside)) }

        val rootTooLarge = buildIso(
            volumeSectors = 40,
            supplementary = true,
            supplementaryRootSector = 39,
            supplementaryRootSize = 4096,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(rootTooLarge)) }

        val rootOverlapsDescriptors = buildIso(
            volumeSectors = 40,
            supplementary = true,
            supplementaryRootSector = 17,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(rootOverlapsDescriptors)) }

        val rootMirror = buildIso(volumeSectors = 40, supplementary = true).also { image ->
            image[17 * 2048 + 156 + 6] = 21
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(rootMirror)) }
    }

    @Test
    fun rejectsMissingAmbiguousOrTruncatedSupplementaryDescriptors() {
        val missingPrimary = buildIso(volumeSectors = 40).also { image ->
            writeDescriptorHeader(image, 16 * 2048, 2)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(missingPrimary)) }

        val multiplePrimary = buildIso(volumeSectors = 40).also { image ->
            writeDescriptorHeader(image, 17 * 2048, 1)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(multiplePrimary)) }

        val multipleSupplementary = buildIso(volumeSectors = 40, supplementary = true).also { image ->
            writeDescriptorHeader(image, 18 * 2048, 2)
        }
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(multipleSupplementary)) }

        val truncated = buildIso(volumeSectors = 40, supplementary = true)
        assertUnsupported {
            IsoVolumeBackup.probe(ReadOnlyDevice(truncated, sizeBytes = 17L * 2048L + 1024L))
        }
    }

    @Test
    fun rejectsMalformedBlockDeviceSectorSizesWithControlledIoException() {
        val image = buildIso(volumeSectors = 40)
        for (blockSize in listOf(0, -512, 128 * 1024)) {
            val error = assertThrows(IOException::class.java) {
                IsoVolumeBackup.probe(ReadOnlyDevice(image, blockSize = blockSize))
            }
            assertFalse(error is UnsupportedIsoVolumeException)
            assertTrue(error.message.orEmpty().contains("sector size"))
        }
    }

    @Test
    fun acceptsHybridGptWithinDeclaredRegionWithOrWithoutProtectiveMbr() {
        val volumeBytes = 40L * 2048L
        val volumeMbrSectors = volumeBytes / 512L

        val isohybrid = buildIso(volumeSectors = 40)
        putMbrPartition(isohybrid, type = 0x17, startSector = 0, count = volumeMbrSectors)
        writeGptHeader(
            isohybrid,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        putGptEntry(isohybrid, entryIndex = 0, entrySize = 128, startLba = 64, endLba = 127)
        assertEquals(volumeBytes, IsoVolumeBackup.probe(ReadOnlyDevice(isohybrid)))

        val protective = buildIso(volumeSectors = 40)
        putMbrPartition(protective, type = 0xEE, startSector = 1, count = volumeMbrSectors - 1)
        writeGptHeader(
            protective,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        putGptEntry(protective, entryIndex = 0, entrySize = 128, startLba = 64, endLba = 127)
        assertEquals(volumeBytes, IsoVolumeBackup.probe(ReadOnlyDevice(protective)))
    }

    @Test
    fun rejectsHybridGptExtendingBeyondDeclaredRegion() {
        val volumeBytes = 40L * 2048L
        val volumeMbrSectors = volumeBytes / 512L
        val image = buildIso(volumeSectors = 40)
        putMbrPartition(image, type = 0x17, startSector = 0, count = volumeMbrSectors)
        writeGptHeader(
            image,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        putGptEntry(image, entryIndex = 0, entrySize = 128, startLba = 64, endLba = 160)

        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(image)) }
    }

    @Test
    fun guardsGptAt512ByteOffsetsOnFourKBlockDevice() {
        val declaredSectors = 33L
        val declaredBytes = declaredSectors * 2048L
        val deviceBytes = 40 * 2048
        val image = buildIso(volumeSectors = declaredSectors, allocatedBytes = deviceBytes)
        val declaredMbrSectors = declaredBytes / 512L
        putMbrPartition(image, type = 0x17, startSector = 0, count = declaredMbrSectors)
        writeGptHeader(
            image,
            backupLba = declaredMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        putGptEntry(image, entryIndex = 0, entrySize = 128, startLba = 64, endLba = 127)
        val device = ReadOnlyDevice(image, sizeBytes = deviceBytes.toLong(), blockSize = 4096)
        assertEquals(declaredBytes, IsoVolumeBackup.probe(device))

        putGptEntry(image, entryIndex = 0, entrySize = 128, startLba = 64, endLba = 132)
        assertUnsupported {
            IsoVolumeBackup.probe(ReadOnlyDevice(image, sizeBytes = deviceBytes.toLong(), blockSize = 4096))
        }
    }

    @Test
    fun rejectsEmptyOrMalformedHybridGpt() {
        val volumeBytes = 40L * 2048L
        val volumeMbrSectors = volumeBytes / 512L
        fun baseImage(): ByteArray = buildIso(volumeSectors = 40).also { image ->
            putMbrPartition(image, type = 0x17, startSector = 0, count = volumeMbrSectors)
        }

        val empty = baseImage()
        writeGptHeader(
            empty,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 0,
            entrySize = 128,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(empty)) }

        val missingSignature = baseImage()
        putMbrPartition(missingSignature, type = 0xEE, startSector = 1, count = volumeMbrSectors - 1)
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(missingSignature)) }

        val badHeaderSize = baseImage()
        writeGptHeader(
            badHeaderSize,
            headerSize = 513,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badHeaderSize)) }

        val badCurrentLba = baseImage()
        writeGptHeader(
            badCurrentLba,
            currentLba = 2,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badCurrentLba)) }

        val backupBeyondVolume = baseImage()
        writeGptHeader(
            backupBeyondVolume,
            backupLba = volumeMbrSectors,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(backupBeyondVolume)) }

        val entriesAtHeader = baseImage()
        writeGptHeader(
            entriesAtHeader,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 1,
            entryCount = 1,
            entrySize = 128,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(entriesAtHeader)) }

        val badEntrySize = baseImage()
        writeGptHeader(
            badEntrySize,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 64,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(badEntrySize)) }

        val arrayTooLarge = baseImage()
        writeGptHeader(
            arrayTooLarge,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 4096,
            entrySize = 4096,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(arrayTooLarge)) }

        val arrayBeyondVolume = baseImage()
        writeGptHeader(
            arrayBeyondVolume,
            backupLba = volumeMbrSectors - 1,
            entriesLba = volumeMbrSectors,
            entryCount = 1,
            entrySize = 128,
        )
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(arrayBeyondVolume)) }

        val invalidPartition = baseImage()
        writeGptHeader(
            invalidPartition,
            backupLba = volumeMbrSectors - 1,
            entriesLba = 2,
            entryCount = 1,
            entrySize = 128,
        )
        putGptEntry(invalidPartition, entryIndex = 0, entrySize = 128, startLba = 10, endLba = 9)
        assertUnsupported { IsoVolumeBackup.probe(ReadOnlyDevice(invalidPartition)) }
    }

    @Test
    fun propagatesCancellationAndIoErrorsSeparatelyFromUnsupportedFormat() {
        val token = CancellationToken.active().also { it.cancel() }
        assertThrows(OperationCancelledException::class.java) {
            IsoVolumeBackup.probe(ReadOnlyDevice(buildIso(volumeSectors = 40)), token)
        }

        val failingDevice = ReadOnlyDevice(buildIso(volumeSectors = 40)).apply { failReadWith = IOException("usb io") }
        val error = assertThrows(IOException::class.java) {
            IsoVolumeBackup.probe(failingDevice)
        }
        assertTrue(error.message == "usb io")
        assertFalse(error is UnsupportedIsoVolumeException)

        val shortDevice = ReadOnlyDevice(buildIso(volumeSectors = 40)).apply { shortReads = true }
        val shortError = assertThrows(IOException::class.java) {
            IsoVolumeBackup.probe(shortDevice)
        }
        assertFalse(shortError is UnsupportedIsoVolumeException)
    }

    private fun assertUnsupported(block: () -> Unit) {
        assertThrows(UnsupportedIsoVolumeException::class.java) { block() }
    }

    private fun buildIso(
        volumeSectors: Long,
        allocatedBytes: Int = 40 * 2048,
        bootDescriptor: Boolean = false,
        supplementary: Boolean = false,
        rootSector: Int = 20,
        rootSize: Long = 2048,
        supplementaryRootSector: Int = rootSector,
        supplementaryRootSize: Long = rootSize,
    ): ByteArray {
        val image = ByteArray(allocatedBytes)
        var nextSector = 16
        if (bootDescriptor) {
            writeDescriptorHeader(image, 16 * 2048, 0)
            "EL TORITO SPECIFICATION".encodeToByteArray().copyInto(image, 16 * 2048 + 7)
            nextSector++
        }
        val pvd = nextSector * 2048
        writeDescriptorHeader(image, pvd, 1)
        writeVolumeFields(image, pvd, volumeSectors, rootSector, rootSize)
        nextSector++
        if (supplementary) {
            val svd = nextSector * 2048
            writeDescriptorHeader(image, svd, 2)
            writeVolumeFields(image, svd, volumeSectors, supplementaryRootSector, supplementaryRootSize)
            image[svd + 88] = 0x25
            image[svd + 89] = 0x2f
            image[svd + 90] = 0x45
            nextSector++
        }
        writeDescriptorHeader(image, nextSector * 2048, 255)
        return image
    }

    private fun writeVolumeFields(
        image: ByteArray,
        descriptorOffset: Int,
        volumeSectors: Long,
        rootSector: Int,
        rootSize: Long,
    ) {
        putBothEndianInt(image, descriptorOffset + 80, volumeSectors)
        putBothEndianShort(image, descriptorOffset + 128, 2048)
        writeRootRecord(image, descriptorOffset, rootSector.toLong(), rootSize)
    }

    private fun writeDescriptorHeader(image: ByteArray, offset: Int, type: Int) {
        image[offset] = type.toByte()
        "CD001".encodeToByteArray().copyInto(image, offset + 1)
        image[offset + 6] = 1
    }

    private fun writeRootRecord(image: ByteArray, pvdOffset: Int, extent: Long, size: Long) {
        val offset = pvdOffset + 156
        image[offset] = 34
        image[offset + 1] = 0
        putBothEndianInt(image, offset + 2, extent)
        putBothEndianInt(image, offset + 10, size)
        image[offset + 25] = 0x02
        image[offset + 28] = 1
        image[offset + 32] = 1
        image[offset + 33] = 0
    }

    private fun putMbrPartition(image: ByteArray, type: Int, startSector: Long, count: Long) {
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        val entry = 446
        image[entry + 4] = type.toByte()
        putU32Le(image, entry + 8, startSector)
        putU32Le(image, entry + 12, count)
    }

    private fun writeGptHeader(
        image: ByteArray,
        offset: Int = 512,
        headerSize: Int = 92,
        currentLba: Long = 1,
        backupLba: Long,
        entriesLba: Long,
        entryCount: Int,
        entrySize: Int,
    ) {
        "EFI PART".encodeToByteArray().copyInto(image, offset)
        putU32Le(image, offset + 8, 0x0001_0000L)
        putU32Le(image, offset + 12, headerSize.toLong())
        putU64Le(image, offset + 24, currentLba)
        putU64Le(image, offset + 32, backupLba)
        putU64Le(image, offset + 40, 34)
        putU64Le(image, offset + 48, maxOf(34L, backupLba - 1L))
        putU64Le(image, offset + 72, entriesLba)
        putU32Le(image, offset + 80, entryCount.toLong())
        putU32Le(image, offset + 84, entrySize.toLong())
    }

    private fun putGptEntry(
        image: ByteArray,
        entryIndex: Int,
        entrySize: Int,
        startLba: Long,
        endLba: Long,
        entriesOffset: Int = 2 * 512,
    ) {
        val base = entriesOffset + entryIndex * entrySize
        for (index in 0 until 16) {
            image[base + index] = 0x11
        }
        putU64Le(image, base + 32, startLba)
        putU64Le(image, base + 40, endLba)
    }

    private fun putU64Le(image: ByteArray, offset: Int, value: Long) {
        putU32Le(image, offset, value and 0xffff_ffffL)
        putU32Le(image, offset + 4, (value ushr 32) and 0xffff_ffffL)
    }

    private fun putBothEndianInt(image: ByteArray, offset: Int, value: Long) {
        putU32Le(image, offset, value)
        image[offset + 4] = ((value ushr 24) and 0xff).toByte()
        image[offset + 5] = ((value ushr 16) and 0xff).toByte()
        image[offset + 6] = ((value ushr 8) and 0xff).toByte()
        image[offset + 7] = (value and 0xff).toByte()
    }

    private fun putBothEndianShort(image: ByteArray, offset: Int, value: Int) {
        image[offset] = (value and 0xff).toByte()
        image[offset + 1] = ((value ushr 8) and 0xff).toByte()
        image[offset + 2] = ((value ushr 8) and 0xff).toByte()
        image[offset + 3] = (value and 0xff).toByte()
    }

    private fun putU32Le(image: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) {
            image[offset + index] = ((value ushr (8 * index)) and 0xff).toByte()
        }
    }

    private open class ReadOnlyDevice(
        protected val data: ByteArray,
        override val sizeBytes: Long = data.size.toLong(),
        override val blockSize: Int = 512,
    ) : SeekableBlockDevice {
        var position = 0L
        var writeCount = 0
        var flushCount = 0
        var closed = false
        var failReadWith: IOException? = null
        var shortReads = false

        override fun seek(byteOffset: Long) {
            if (byteOffset < 0 || byteOffset > sizeBytes) throw IOException("Bad seek $byteOffset")
            position = byteOffset
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            failReadWith?.let { throw it }
            if (position >= sizeBytes) return 0
            val requested = minOf(length.toLong(), sizeBytes - position).toInt()
            if (shortReads && requested > 1) return requested - 1
            if (position < data.size.toLong()) {
                val from = position.toInt()
                val copied = minOf(requested, data.size - from)
                data.copyInto(buffer, offset, from, from + copied)
                if (copied < requested) buffer.fill(0, offset + copied, offset + requested)
            } else {
                buffer.fill(0, offset, offset + requested)
            }
            position += requested
            return requested
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            writeCount++
            throw AssertionError("Device write is forbidden")
        }

        override fun flush() {
            flushCount++
        }

        override fun close() {
            closed = true
        }
    }
}
