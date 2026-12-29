package io.github.rufid.usb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.DialogInterface
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.TextView
import io.github.rufid.MainActivity
import io.github.rufid.R
import io.github.rufid.core.CancellationToken
import io.github.rufid.core.MinimalIso9660Image
import io.github.rufid.ntfs.NtfsNativeTools
import io.github.rufid.storage.AndroidUriImageSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowContentResolver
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
        ReflectionHelpers.setField(usbInterface, "mEndpoints", arrayOf(massStorage.inEndpoint, massStorage.outEndpoint))
        ReflectionHelpers.setField(usbDevice, "mInterfaces", arrayOf(usbInterface))
    }

    @Test
    fun bootWimWithoutInstallerIsRejectedBeforeClaimingUsb() {
        val iso = MinimalIso9660Image()
            .file("BOOTMGR.", byteArrayOf(1))
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(2))
            .file("SOURCES/BOOT.WIM", byteArrayOf(3))
            .build()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val methods = mapOf(
                "windowsFat32ModeButton" to R.string.main_write_mode_windows_fat32,
                "windowsNtfsMbrModeButton" to R.string.main_write_mode_windows_ntfs_mbr,
                "windowsNtfsGptModeButton" to R.string.main_write_mode_windows_ntfs_gpt,
            )
            for ((button, label) in methods) {
                val message = activity.confirmIso(iso, button)
                assertTrue(message, message.contains(activity.getString(label)))
                assertTrue("Unexpected USB calls: ${ShadowUsbDeviceConnection.calls}", ShadowUsbDeviceConnection.calls.isEmpty())
                assertTrue(ShadowUsbDeviceConnection.trace.isEmpty())
                assertTrue(message, message.contains("sources/install.wim") && message.contains("sources/install.esd"))
                assertFalse(message, message.contains("bootmgr"))
                assertTrue(message, message.contains("WinPE"))
            }
        }
    }

    @Test
    fun onlyExplicitWinPeModeCanClaimUsbForARecoveryIso() {
        val iso = MinimalIso9660Image()
            .file("BOOTMGR.", byteArrayOf(1))
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(2))
            .file("EFI/Microsoft/Boot/BCD", byteArrayOf(3))
            .file("SSTR/boot.sdi", byteArrayOf(4))
            .file("SSTR/recovery11x64.wim", byteArrayOf(5))
            .build()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val options = ReflectionHelpers.getField<View>(activity, "windowsOptionsContainer")
            for (button in listOf("windowsFat32ModeButton", "windowsNtfsMbrModeButton", "windowsNtfsGptModeButton")) {
                val message = activity.confirmIso(iso, button)
                assertTrue(message, message.contains("sources/install.wim") && message.contains("WinPE FAT32"))
                assertEquals(View.VISIBLE, options.visibility)
            }
            assertTrue(ShadowUsbDeviceConnection.calls.isEmpty())
            assertTrue(ShadowUsbDeviceConnection.trace.isEmpty())
            RandomAccessFile(File(activity.cacheDir, "mock-usb.img"), "rw").use { disk ->
                disk.setLength(96L * 1024 * 1024)
                ShadowUsbDeviceConnection.disk = disk
                var opens = 0
                val message = activity.confirmIso(iso, "winPeFat32ModeButton") {
                    opens++
                    assertTrue(ShadowUsbDeviceConnection.calls.isEmpty())
                }
                assertEquals(1, opens)
                assertEquals(View.GONE, options.visibility)
                assertEquals(activity.getString(R.string.main_status_winpe_fat32_finished, "test.iso"), message)
                assertEquals(listOf(TEST_UNIT_READY, 0x25, SCSI_WRITE_10), ShadowUsbDeviceConnection.trace.take(3))
                assertEquals(0x35, ShadowUsbDeviceConnection.trace.last()) // SYNCHRONIZE CACHE
                assertReleasedAndClosed()

                ShadowUsbDeviceConnection.trace.clear()
                ShadowUsbDeviceConnection.calls.clear()
                ReflectionHelpers.callInstanceMethod<Unit>(activity, "verifySelectedImage")
                assertEquals(activity.getString(R.string.main_verify_winpe_fat32_success), activity.awaitStatus())
                assertTrue(ShadowUsbDeviceConnection.trace.contains(0x28)) // READ(10)
                assertFalse(ShadowUsbDeviceConnection.trace.contains(SCSI_WRITE_10))
                assertReleasedAndClosed()
            }
        }
    }

    @Test
    fun incompleteWinPeWrongModeAndTargetChangesStopBeforeUsbClaim() {
        val recovery = MinimalIso9660Image()
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(1))
            .file("SOURCES/BOOT.WIM", byteArrayOf(2))
        val incomplete = recovery.build()
        val complete = recovery.file("BOOT/BOOT.SDI", byteArrayOf(3))
            .file("EFI/MICROSOFT/BOOT/BCD", byteArrayOf(4)).build(joliet = true)
        val installer = recovery.file("BOOTMGR", byteArrayOf(5)).file("SOURCES/INSTALL.WIM", byteArrayOf(6)).build()
        val wrongEfiDirectory = MinimalIso9660Image()
            .file(" EFI/BOOT/BOOTX64.EFI", byteArrayOf(1))
            .file(" EFI/Microsoft/Boot/BCD", byteArrayOf(2))
            .file("boot/boot.sdi", byteArrayOf(3))
            .file("sources/boot.wim", byteArrayOf(4))
            .build(joliet = true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val button = "winPeFat32ModeButton"
            for (iso in listOf(incomplete, installer, wrongEfiDirectory)) {
                val message = activity.confirmIso(iso, button)
                assertTrue(message, message.contains(activity.getString(R.string.main_error_winpe_iso)))
            }
            val cancelled = activity.confirmIso(complete, button) {
                ReflectionHelpers.getField<CancellationToken>(activity, "currentOperation").cancel()
            }
            assertTrue(cancelled, cancelled.contains("cancelled"))
            val changed = activity.confirmIso(complete, button) {
                val generation = ReflectionHelpers.getField<Int>(activity, "usbGeneration")
                ReflectionHelpers.setField(activity, "usbGeneration", generation + 1)
            }
            assertTrue(changed, changed.contains(activity.getString(R.string.main_error_usb_connection_changed_scan)))
            assertTrue(ShadowUsbDeviceConnection.calls.isEmpty())
            assertTrue(ShadowUsbDeviceConnection.trace.isEmpty())
        }
    }

    @Test
    fun unusableRecoveryFilesStopBeforeUsbClaim() {
        fun withExtraFile(name: String, size: Long) = MinimalIso9660Image()
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(1))
            .file("EFI/Microsoft/Boot/BCD", byteArrayOf(2))
            .file("boot/boot.sdi", byteArrayOf(3))
            .file("sources/boot.wim", byteArrayOf(4))
            .file(name, byteArrayOf(5), declaredSize = size)
            .build(joliet = true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val button = "winPeFat32ModeButton"
            val truncated = activity.confirmIso(withExtraFile("Tools/file.bin", 1_000_000), button)
            assertTrue(truncated, truncated.contains("extends beyond the source image"))
            val invalid = activity.confirmIso(withExtraFile("Tools/invalid.", 1), button)
            assertTrue(invalid, invalid.contains("unsafe ending"))
            assertTrue(ShadowUsbDeviceConnection.calls.isEmpty())
            assertTrue(ShadowUsbDeviceConnection.trace.isEmpty())
        }
    }

    @Test
    fun installerWithEsdReachesUsbProbeAfterConfirmation() {
        val iso = MinimalIso9660Image()
            .file("BOOTMGR.", byteArrayOf(1))
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(2))
            .file("SOURCES/INSTALL.ESD", byteArrayOf(3))
            .build()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val message = controller.get().confirmIso(iso, "windowsFat32ModeButton")
            // The mock fails the first readiness probe. No writes can follow it.
            assertEquals(message, listOf(TEST_UNIT_READY, MASS_STORAGE_RESET), ShadowUsbDeviceConnection.trace)
            assertReleasedAndClosed()
        }
    }

    @Test
    fun missingNtfsRuntimeStopsBeforeClaimingUsb() = checkNtfsPreflight {
        applicationInfo.sourceDir = null
        getString(R.string.main_error_ntfs_runtime_not_packaged)
    }

    @Test
    fun failedNtfsExtractionStopsBeforeClaimingUsb() = checkNtfsPreflight {
        // Both helpers are packaged, but the second cannot be written to its destination.
        val apk = File(cacheDir, "test.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            for (name in listOf(NtfsNativeTools.MKNTFS_SO, NtfsNativeTools.STREAM_SO)) {
                zip.putNextEntry(ZipEntry("lib/${Build.SUPPORTED_ABIS.first()}/$name"))
                zip.write(1)
                zip.closeEntry()
            }
        }
        applicationInfo.sourceDir = apk.path
        assertTrue(filesDir.resolve("ntfs-tools").resolve(NtfsNativeTools.STREAM_SO).mkdirs())
        NtfsNativeTools.STREAM_SO
    }

    private fun checkNtfsPreflight(setup: MainActivity.() -> String) {
        val iso = MinimalIso9660Image()
            .file("BOOTMGR.", byteArrayOf(1))
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(2))
            .file("SOURCES/INSTALL.WIM", byteArrayOf(3))
            .build()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val info = activity.applicationInfo
            val originalDir = info.nativeLibraryDir
            val originalApk = info.sourceDir
            try {
                info.nativeLibraryDir = null
                val expectedError = activity.setup()
                for (button in listOf("windowsNtfsMbrModeButton", "windowsNtfsGptModeButton")) {
                    val message = activity.confirmIso(iso, button)
                    assertTrue(message, message.contains(expectedError))
                }
                assertTrue(ShadowUsbDeviceConnection.calls.isEmpty())
                assertTrue(ShadowUsbDeviceConnection.trace.isEmpty())
            } finally {
                info.nativeLibraryDir = originalDir
                info.sourceDir = originalApk
            }
        }
    }

    @Test
    fun cancellationOrNewUsbConnectionDuringIsoCheckPreventsClaim() {
        val iso = MinimalIso9660Image()
            .file("BOOTMGR.", byteArrayOf(1))
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(2))
            .file("SOURCES/INSTALL.WIM", byteArrayOf(3))
            .build()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val cancelled = activity.confirmIso(iso, "windowsFat32ModeButton") {
                ReflectionHelpers.getField<CancellationToken>(activity, "currentOperation").cancel()
            }
            assertTrue(cancelled, cancelled.contains("cancelled"))
            val changed = activity.confirmIso(iso, "windowsFat32ModeButton") {
                val generation = ReflectionHelpers.getField<Int>(activity, "usbGeneration")
                ReflectionHelpers.setField(activity, "usbGeneration", generation + 1)
            }
            assertTrue(changed, changed.contains(activity.getString(R.string.main_error_usb_connection_changed_scan)))
            assertTrue(ShadowUsbDeviceConnection.calls.isEmpty())
            assertTrue(ShadowUsbDeviceConnection.trace.isEmpty())
        }
    }

    private fun MainActivity.confirmIso(iso: ByteArray, button: String, onOpen: () -> Unit = {}): String {
        val file = File(cacheDir, "test.iso").apply { writeBytes(iso) }
        val provider = TestIsoProvider(file, onOpen)
        provider.attachInfo(this, ProviderInfo().apply { authority = "test.iso" })
        ShadowContentResolver.registerProviderInternal("test.iso", provider)
        val source = AndroidUriImageSource(Uri.parse("content://test.iso/image"), file.name, file.length())
        ReflectionHelpers.setField(this, "selectedImage", source)
        ReflectionHelpers.getField<TextView>(this, button).performClick()
        ReflectionHelpers.callInstanceMethod<Unit>(this, "confirmAndWriteImage")
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        return awaitStatus()
    }

    private fun MainActivity.awaitStatus(): String {
        val main = shadowOf(Looper.getMainLooper())
        main.idle() // Dispatch the confirmation click before checking the worker.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (ReflectionHelpers.getField<Any?>(this, "currentOperation") != null && System.nanoTime() < deadline) {
            Thread.sleep(10)
            main.idle()
        }
        assertNull("ISO check timed out", ReflectionHelpers.getField<Any?>(this, "currentOperation"))
        return ReflectionHelpers.getField<TextView>(this, "statusText").text.toString()
    }

    // The callback runs after confirmation, as the worker opens the ISO.
    private class TestIsoProvider(private val file: File, private val onOpen: () -> Unit) : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            onOpen()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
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
    private var tag = 0
    private var command = 0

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
        // The default mock fails its first probe. An opt-in sparse file lets
        // the real BOT transport complete a write and a read-only verification.
        val target = disk
        if (length == 31) {
            command = buffer!![offset + 15].toInt() and 0xff
            trace.add(command)
            if (target == null) return -1
            tag = ByteBuffer.wrap(buffer, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            when (command) {
                0x28, 0x2a -> target.seek(ByteBuffer.wrap(buffer, offset + 17, 4).int.toLong() * 512)
                0x00, 0x25, 0x35 -> Unit
                else -> error("Unexpected mock SCSI command $command")
            }
            return length
        }
        requireNotNull(target)
        requireNotNull(buffer)
        when {
            length == 13 -> ByteBuffer.wrap(buffer, offset, length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x53425355).putInt(tag).putInt(0).put(0)
            command == 0x25 -> ByteBuffer.wrap(buffer, offset, length).putInt((target.length() / 512 - 1).toInt()).putInt(512)
            command == 0x2a -> target.write(buffer, offset, length)
            command == 0x28 -> target.readFully(buffer, offset, length)
            else -> error("Unexpected mock bulk transfer of $length bytes")
        }
        return length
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
        var disk: RandomAccessFile? = null

        fun reset() {
            calls.clear()
            trace.clear()
            disk = null
        }
    }
}
