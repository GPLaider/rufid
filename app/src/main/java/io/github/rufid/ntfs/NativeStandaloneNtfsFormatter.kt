package io.github.rufid.ntfs

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.partition.PartitionPlan
import io.github.rufid.partition.StandaloneNtfsPartitionFormatter
import java.io.File
import java.io.RandomAccessFile

/**
 * Formats an individual partition as NTFS using the already-bundled
 * `librufidmkntfs.so` into a sparse temporary staging file, then streams
 * only allocated extents directly to the USB partition and compares them back.
 */
class NativeStandaloneNtfsFormatter(
    private val nativeLibraryDir: File,
    private val cacheDir: File,
    private val launcher: NtfsProcessLauncher = RealNtfsProcessLauncher.forAndroid(cacheDir),
    private val toolResolver: (String) -> File = { name -> NtfsNativeTools.resolve(nativeLibraryDir, name) },
) : StandaloneNtfsPartitionFormatter {
    override fun formatPartition(
        blockDevice: SeekableBlockDevice,
        partitionPlan: PartitionPlan,
        label: String,
        cancellationToken: CancellationToken,
        onProgress: (Progress) -> Unit,
    ) {
        val partitionBytes = partitionPlan.sectorCount * partitionPlan.sectorSize.toLong()
        val staging = File(cacheDir, "rufid-mkntfs-${System.nanoTime()}.img")
        try {
            cancellationToken.throwIfCancelled()
            staging.parentFile?.mkdirs()
            RandomAccessFile(staging, "rw").use { it.setLength(partitionBytes) }

            val cleanLabel = label.trim().take(32).ifEmpty { "RUFID" }
            val mkntfs = toolResolver(NtfsNativeTools.MKNTFS_SO)
            val command = listOf(
                mkntfs.absolutePath,
                "-Q",
                "-F",
                "-s", partitionPlan.sectorSize.toString(),
                "-p", partitionPlan.startSector.toString(),
                "-H", "255",
                "-S", "63",
                "-L", cleanLabel,
                "-T",
                staging.absolutePath,
                partitionPlan.sectorCount.toString(),
            )
            launcher.run(
                command = command,
                onCancelCheck = { cancellationToken.throwIfCancelled() },
            ).requireSuccess("mkntfs")

            val deviceOffset = partitionPlan.startSector * partitionPlan.sectorSize.toLong()
            SparseBlockDeviceIO.writeAllocatedExtents(
                blockDevice = blockDevice,
                deviceByteOffset = deviceOffset,
                source = staging,
                logicalLength = partitionBytes,
                cancellationToken = cancellationToken,
            ) { done, total ->
                onProgress(Progress(done, total, Progress.Phase.CopyingSparse))
            }
            SparseBlockDeviceIO.compareAllocatedExtents(
                blockDevice = blockDevice,
                deviceByteOffset = deviceOffset,
                source = staging,
                logicalLength = partitionBytes,
                cancellationToken = cancellationToken,
            ) { done, total ->
                onProgress(Progress(done, total, Progress.Phase.ComparingSparse))
            }
        } finally {
            staging.delete()
        }
    }
}
