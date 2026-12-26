package io.github.rufid

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.IsoVolumeBackup
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.UnsupportedIsoVolumeException
import io.github.rufid.usb.UsbTarget
import java.io.IOException

internal enum class BackupFormat(
    val suggestedFileName: String,
    val compressGzip: Boolean,
) {
    Raw("rufid-usb-backup.img", false),
    Gzip("rufid-usb-backup.img.gz", true),
    IsoVolume("rufid-usb-volume.iso", false),
}

internal data class BackupIdentity(
    val generation: Int,
    val target: UsbTarget,
    val label: String,
)

internal data class BackupRequest(
    val format: BackupFormat,
    val identity: BackupIdentity,
    val capacityBytes: Long,
    val exportByteCount: Long? = null,
)

internal sealed interface BackupPreflightOutcome {
    data class Ready(val capacityBytes: Long, val exportByteCount: Long?) : BackupPreflightOutcome
    data class UnsupportedIso(val capacityBytes: Long) : BackupPreflightOutcome
}

internal class BackupSourceChangedException : IOException("Backup source changed.")

internal object BackupExporter {
    fun preflight(
        format: BackupFormat,
        device: SeekableBlockDevice,
        token: CancellationToken = CancellationToken.None,
    ): BackupPreflightOutcome {
        token.throwIfCancelled()
        val capacityBytes = device.sizeBytes
        return when (format) {
            BackupFormat.Raw, BackupFormat.Gzip -> BackupPreflightOutcome.Ready(capacityBytes, null)
            BackupFormat.IsoVolume -> try {
                val exportBytes = IsoVolumeBackup.probe(device, token)
                BackupPreflightOutcome.Ready(capacityBytes, exportBytes)
            } catch (_: UnsupportedIsoVolumeException) {
                token.throwIfCancelled()
                BackupPreflightOutcome.UnsupportedIso(capacityBytes)
            }
        }
    }

    /** Revalidates the device identity and ISO length immediately before opening the output. */
    fun verifiedByteCount(
        request: BackupRequest,
        device: SeekableBlockDevice,
        token: CancellationToken = CancellationToken.None,
    ): Long {
        token.throwIfCancelled()
        if (device.sizeBytes != request.capacityBytes) throw BackupSourceChangedException()
        return when (request.format) {
            BackupFormat.Raw, BackupFormat.Gzip -> device.sizeBytes
            BackupFormat.IsoVolume -> {
                val expected = request.exportByteCount ?: throw BackupSourceChangedException()
                val actual = try {
                    IsoVolumeBackup.probe(device, token)
                } catch (_: UnsupportedIsoVolumeException) {
                    throw BackupSourceChangedException()
                }
                if (actual != expected) throw BackupSourceChangedException()
                actual
            }
        }
    }
}

internal sealed interface BackupPickerDecision {
    data class Proceed(val request: BackupRequest) : BackupPickerDecision
    data object Cancelled : BackupPickerDecision
    data object Expired : BackupPickerDecision
    data object NoDocument : BackupPickerDecision
}

internal fun resolveBackupPickerResult(
    succeeded: Boolean,
    pendingRequest: BackupRequest?,
    hasUri: Boolean,
): BackupPickerDecision = when {
    !succeeded -> BackupPickerDecision.Cancelled
    pendingRequest == null -> BackupPickerDecision.Expired
    !hasUri -> BackupPickerDecision.NoDocument
    else -> BackupPickerDecision.Proceed(pendingRequest)
}
