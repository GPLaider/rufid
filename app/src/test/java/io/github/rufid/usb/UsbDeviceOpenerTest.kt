package io.github.rufid.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], shadows = [ShadowUsbDeviceConnection::class])
class UsbDeviceOpenerTest {
    private lateinit var massStorage: UsbMassStorageDevice

    @Before
    fun setUp() {
        ShadowUsbDeviceConnection.reset()
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val usbDevice = Shadow.newInstanceOf(UsbDevice::class.java)
        ReflectionHelpers.setField(usbDevice, "mName", "Test Mass Storage")
        shadowOf(manager).addOrUpdateUsbDevice(usbDevice, true)
        val usbInterface = ReflectionHelpers.callConstructor(
            UsbInterface::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType!!, 0),
            ClassParameter.from(Int::class.javaPrimitiveType!!, 0),
            ClassParameter.from(String::class.java, "Mass Storage"),
            ClassParameter.from(Int::class.javaPrimitiveType!!, UsbConstants.USB_CLASS_MASS_STORAGE),
            ClassParameter.from(Int::class.javaPrimitiveType!!, 6),
            ClassParameter.from(Int::class.javaPrimitiveType!!, 0x50),
        )
        massStorage = UsbMassStorageDevice(
            manager,
            usbDevice,
            usbInterface,
            endpoint(UsbConstants.USB_DIR_IN or 1),
            endpoint(UsbConstants.USB_DIR_OUT or 2),
        )
    }

    @Test
    fun failedProbeAndGroupedOpenResetBeforeAnyWrite() {
        expectIOException { UsbDeviceOpener.open(massStorage) }
        assertEquals(listOf(TEST_UNIT_READY, MASS_STORAGE_RESET), ShadowUsbDeviceConnection.trace)
        assertFalse(ShadowUsbDeviceConnection.trace.contains(SCSI_WRITE_10))
        assertReleasedAndClosed()

        ShadowUsbDeviceConnection.reset()
        val peakFailure = expectIOException { UsbDeviceOpener.open(massStorage, peak = 262144) }
        assertTrue(peakFailure.message.orEmpty().contains("MASS_STORAGE_RESET"))
        assertEquals(listOf(MASS_STORAGE_RESET), ShadowUsbDeviceConnection.trace)
        assertReleasedAndClosed()
    }

    private fun endpoint(address: Int): UsbEndpoint =
        ReflectionHelpers.callConstructor(
            UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType!!, address),
            ClassParameter.from(Int::class.javaPrimitiveType!!, UsbConstants.USB_ENDPOINT_XFER_BULK),
            ClassParameter.from(Int::class.javaPrimitiveType!!, 512),
            ClassParameter.from(Int::class.javaPrimitiveType!!, 0),
        )

    private fun expectIOException(block: () -> Unit): IOException {
        try {
            block()
        } catch (failure: IOException) {
            return failure
        }
        throw AssertionError("Expected IOException")
    }

    private fun assertReleasedAndClosed() {
        assertTrue(ShadowUsbDeviceConnection.calls.contains("releaseInterface"))
        assertTrue(ShadowUsbDeviceConnection.calls.contains("close"))
    }

    private companion object {
        const val TEST_UNIT_READY = 0x00
        const val MASS_STORAGE_RESET = 0xFF
        const val SCSI_WRITE_10 = 0x2A
    }
}

@Implements(UsbDeviceConnection::class)
class ShadowUsbDeviceConnection {
    @Implementation
    fun claimInterface(intf: UsbInterface?, force: Boolean): Boolean {
        calls.add("claimInterface")
        return true
    }

    @Implementation
    fun setInterface(intf: UsbInterface?): Boolean {
        calls.add("setInterface")
        return true
    }

    @Implementation
    fun releaseInterface(intf: UsbInterface?): Boolean {
        calls.add("releaseInterface")
        return true
    }

    @Implementation
    fun close() {
        calls.add("close")
    }

    @Implementation
    fun bulkTransfer(
        endpoint: UsbEndpoint?,
        buffer: ByteArray?,
        offset: Int,
        length: Int,
        timeout: Int,
    ): Int {
        trace.add(buffer!![offset + 15].toInt() and 0xFF)
        return -1
    }

    @Implementation
    fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray?,
        length: Int,
        timeout: Int,
    ): Int {
        trace.add(request)
        return -1
    }

    companion object {
        val calls = mutableListOf<String>()
        val trace = mutableListOf<Int>()

        fun reset() {
            calls.clear()
            trace.clear()
        }
    }
}
