package io.github.rufid

import io.github.rufid.core.BlockDeviceBackup
import io.github.rufid.core.CancellationToken
import io.github.rufid.core.OperationCancelledException
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.usb.UsbTarget
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupWorkflowTest {
    private val identity = BackupIdentity(
        generation = 3,
        target = UsbTarget("a", 1, 2, 0, 0, 129, 2),
        label = "USB drive",
    )

    @Test
    fun suggestedFileNamesKeepRawAndGzipAndUseIsoSuffix() {
        assertEquals("rufid-usb-backup.img", BackupFormat.Raw.suggestedFileName)
        assertEquals("rufid-usb-backup.img.gz", BackupFormat.Gzip.suggestedFileName)
        assertEquals("rufid-usb-volume.iso", BackupFormat.IsoVolume.suggestedFileName)
        assertFalse(BackupFormat.IsoVolume.suggestedFileName.endsWith(".bin"))
        assertFalse(BackupFormat.IsoVolume.compressGzip)
        assertTrue(BackupFormat.Gzip.compressGzip)
    }

    @Test
    fun refusedSourceReturnsUnsupportedWithoutWritingOrFlushing() {
        val device = FakeDevice(ByteArray(64 * 1024), blockSize = 512)

        val outcome = BackupExporter.preflight(BackupFormat.IsoVolume, device)

        assertTrue(outcome is BackupPreflightOutcome.UnsupportedIso)
        assertEquals(64L * 1024L, (outcome as BackupPreflightOutcome.UnsupportedIso).capacityBytes)
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun validIsoReportsDeclaredLengthAndExportsOnlyThatRange() {
        val declaredSectors = 40
        val capacitySectors = 48
        val image = buildIso(declaredSectors, capacitySectors)
        val device = FakeDevice(image, blockSize = 512)

        val preflight = BackupExporter.preflight(BackupFormat.IsoVolume, device)
        assertTrue(preflight is BackupPreflightOutcome.Ready)
        val ready = preflight as BackupPreflightOutcome.Ready
        assertEquals(capacitySectors * 2048L, ready.capacityBytes)
        assertEquals(declaredSectors * 2048L, ready.exportByteCount)

        val request = BackupRequest(
            format = BackupFormat.IsoVolume,
            identity = identity,
            capacityBytes = ready.capacityBytes,
            exportByteCount = ready.exportByteCount,
        )
        val byteCount = BackupExporter.verifiedByteCount(request, device)
        assertEquals(declaredSectors * 2048L, byteCount)

        val output = ByteArrayOutputStream()
        BlockDeviceBackup(device, bufferSize = 8192).backup(
            output = output,
            byteCount = byteCount,
            compressGzip = false,
            cancellationToken = CancellationToken.None,
        ) {}

        assertTrue(output.toByteArray().contentEquals(image.copyOf(byteCount.toInt())))
        assertFalse(output.toByteArray().contentEquals(image))
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
        assertFalse(device.closed)
    }

    @Test
    fun rawAndGzipUseFullDeviceLengthAndRejectChangedCapacity() {
        val data = ByteArray(24 * 512) { (it % 89).toByte() }
        val device = FakeDevice(data, blockSize = 512)
        for (format in listOf(BackupFormat.Raw, BackupFormat.Gzip)) {
            val request = BackupRequest(format = format, identity = identity, capacityBytes = device.sizeBytes)
            val byteCount = BackupExporter.verifiedByteCount(request, device)
            assertEquals(device.sizeBytes, byteCount)

            val output = ByteArrayOutputStream()
            BlockDeviceBackup(device, bufferSize = 8192).backup(
                output = output,
                byteCount = byteCount,
                compressGzip = format.compressGzip,
                cancellationToken = CancellationToken.None,
            ) {}
            val copied = if (format.compressGzip) {
                GZIPInputStream(output.toByteArray().inputStream()).use { it.readBytes() }
            } else {
                output.toByteArray()
            }
            assertTrue(copied.contentEquals(data))
        }

        val stale = BackupRequest(
            format = BackupFormat.Raw,
            identity = identity,
            capacityBytes = device.sizeBytes - 512,
        )
        assertThrows(BackupSourceChangedException::class.java) {
            BackupExporter.verifiedByteCount(stale, device)
        }
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
    }

    @Test
    fun changedIsoLengthOrFormatFailsBeforeExport() {
        val declaredSectors = 40
        val capacitySectors = 48
        val image = buildIso(declaredSectors, capacitySectors)
        val request = BackupRequest(
            format = BackupFormat.IsoVolume,
            identity = identity,
            capacityBytes = capacitySectors * 2048L,
            exportByteCount = declaredSectors * 2048L,
        )

        val changedLength = buildIso(declaredSectors - 1, capacitySectors)
        assertThrows(BackupSourceChangedException::class.java) {
            BackupExporter.verifiedByteCount(request, FakeDevice(changedLength, blockSize = 512))
        }

        val corrupt = image.copyOf().also { it[16 * 2048 + 4] = 'X'.code.toByte() }
        assertThrows(BackupSourceChangedException::class.java) {
            BackupExporter.verifiedByteCount(request, FakeDevice(corrupt, blockSize = 512))
        }

        assertThrows(BackupSourceChangedException::class.java) {
            BackupExporter.verifiedByteCount(request, FakeDevice(image, blockSize = 512, sizeBytes = 32L * 2048L))
        }
    }

    @Test
    fun cancelledPreflightDoesNotReportUnsupportedOrWrite() {
        val device = FakeDevice(buildIso(40, 48), blockSize = 512)
        val token = CancellationToken.active().also { it.cancel() }

        assertThrows(OperationCancelledException::class.java) {
            BackupExporter.preflight(BackupFormat.IsoVolume, device, token)
        }
        assertEquals(0, device.writeCount)
        assertEquals(0, device.flushCount)
    }

    @Test
    fun pickerResultConsumesSingleRequestAndRejectsStaleOrCancelledState() {
        val request = BackupRequest(
            format = BackupFormat.IsoVolume,
            identity = identity,
            capacityBytes = 48L * 2048L,
            exportByteCount = 40L * 2048L,
        )

        assertEquals(BackupPickerDecision.Cancelled, resolveBackupPickerResult(false, request, true))
        assertEquals(BackupPickerDecision.Expired, resolveBackupPickerResult(true, null, true))
        assertEquals(BackupPickerDecision.NoDocument, resolveBackupPickerResult(true, request, false))
        assertEquals(BackupPickerDecision.Proceed(request), resolveBackupPickerResult(true, request, true))
    }

    private fun buildIso(volumeSectors: Int, allocatedSectors: Int): ByteArray {
        val sectorSize = 2048
        val volumeBytes = volumeSectors * sectorSize
        val image = ByteArray(allocatedSectors * sectorSize) { index ->
            if (index < volumeBytes) 0 else 0x5a.toByte()
        }
        val pvd = 16 * sectorSize
        image[pvd] = 1
        "CD001".encodeToByteArray().copyInto(image, pvd + 1)
        image[pvd + 6] = 1
        putBothEndianInt(image, pvd + 80, volumeSectors)
        putBothEndianShort(image, pvd + 128, sectorSize)
        val root = pvd + 156
        image[root] = 34
        image[root + 1] = 0
        putBothEndianInt(image, root + 2, 20)
        putBothEndianInt(image, root + 10, sectorSize)
        image[root + 25] = 0x02
        image[root + 32] = 1
        image[root + 33] = 0
        val terminator = 17 * sectorSize
        image[terminator] = 255.toByte()
        "CD001".encodeToByteArray().copyInto(image, terminator + 1)
        image[terminator + 6] = 1
        return image
    }

    private fun putBothEndianInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 16).toByte()
        bytes[offset + 3] = (value ushr 24).toByte()
        bytes[offset + 4] = (value ushr 24).toByte()
        bytes[offset + 5] = (value ushr 16).toByte()
        bytes[offset + 6] = (value ushr 8).toByte()
        bytes[offset + 7] = value.toByte()
    }

    private fun putBothEndianShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private class FakeDevice(
        private val bytes: ByteArray,
        override val blockSize: Int,
        override val sizeBytes: Long = bytes.size.toLong(),
    ) : SeekableBlockDevice {
        private var position = 0L
        var writeCount = 0
        var flushCount = 0
        var closed = false

        override fun seek(byteOffset: Long) {
            if (byteOffset < 0L || byteOffset > sizeBytes) throw IOException("Bad seek $byteOffset")
            position = byteOffset
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= sizeBytes) return -1
            val start = position.toInt()
            val available = minOf(length.toLong(), sizeBytes - position).toInt()
            val copied = minOf(available, maxOf(0, bytes.size - start))
            if (copied > 0) bytes.copyInto(buffer, offset, start, start + copied)
            position += available
            return available
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            writeCount++
            throw AssertionError("Backup must not write to the device")
        }

        override fun flush() {
            flushCount++
            throw AssertionError("Backup must not flush the device")
        }

        override fun close() {
            closed = true
        }
    }
}
