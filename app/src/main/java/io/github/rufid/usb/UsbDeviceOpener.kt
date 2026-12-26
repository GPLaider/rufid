package io.github.rufid.usb

import io.github.gplaider.libusboid.ScsiBlockDeviceConfig
import io.github.gplaider.libusboid.android.UsbDeviceOpener as Engine

object UsbDeviceOpener {
    fun open(
        device: UsbMassStorageDevice, peak: Int = 0, extended: Boolean = false, largeWrites: Boolean = false,
    ): UsbScsiBlockDevice {
        if (peak == 4194304) {
            require(extended)
            val disk = if (largeWrites) Engine.openDirectImage(device) else Engine.openPagedReadOnly(device)
            return UsbScsiBlockDevice(disk, peak)
        }
        if (largeWrites) {
            require(extended && (peak == 1048576 || peak == 262144))
            return UsbScsiBlockDevice(Engine.openLargeVerifiedWrites(device, peak), peak)
        }
        if (extended) {
            require(peak == 1048576 || peak == 262144)
            return UsbScsiBlockDevice(Engine.openExtendedReadback(device, bytes = peak), peak)
        }
        return UsbScsiBlockDevice(if (peak == 0) Engine.open(
            device,
            ScsiBlockDeviceConfig(probeBeforeReset = true),
        ) else Engine.openGroupedStream(device, peak).also {
            try {
                it.enableQueuedReadback(adaptive = true)
            } catch (failure: Throwable) {
                it.close()
                throw failure
            }
        }, peak)
    }
}
