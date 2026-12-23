package io.github.rufid.usb

/** Identifies the current attachment and interface. Never persist this across sessions. */
internal data class UsbTarget(
    val path: String, val vendor: Int, val product: Int,
    val number: Int, val alternate: Int, val input: Int, val output: Int,
)

internal val UsbMassStorageDevice.target: UsbTarget
    get() = UsbTarget(device.deviceName, device.vendorId, device.productId,
        usbInterface.id, usbInterface.alternateSetting, inEndpoint.address, outEndpoint.address)

internal fun selectTarget(choices: List<UsbTarget>, chosen: UsbTarget?): UsbTarget? =
    if (chosen == null) choices.singleOrNull() else choices.singleOrNull { it == chosen }
