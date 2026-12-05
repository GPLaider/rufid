package io.github.rufid.windows

import io.github.rufid.core.ByteArraySeekableByteSource
import io.github.rufid.core.ExtractableIsoFile
import io.github.rufid.core.Fat32Image
import io.github.rufid.core.MinimalIso9660Image
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.WindowsIsoExtractor
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsUnattendGeneratorTest {

    @Test
    fun returnsNullWhenDisabled() {
        val options = WindowsCustomizationOptions()
        assertNull(WindowsUnattendGenerator.createFile(options))
    }

    @Test
    fun generatesWellFormedXmlWithAllCustomizations() {
        val options = WindowsCustomizationOptions(
            bypassHardwareRequirements = true,
            bypassOnlineAccount = true,
            disableBitLocker = true,
            skipPrivacyQuestions = true,
        )
        val xml = WindowsUnattendGenerator.generateXml(options)
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))

        assertEquals("unattend", doc.documentElement.localName)
        assertTrue(xml.contains("BypassTPMCheck"))
        assertTrue(xml.contains("BypassSecureBootCheck"))
        assertTrue(xml.contains("BypassRAMCheck"))
        assertTrue(xml.contains("BypassNRO"))
        assertTrue(xml.contains("PreventDeviceEncryption"))
        assertTrue(xml.contains("<HideOnlineAccountScreens>true</HideOnlineAccountScreens>"))
        assertTrue(xml.contains("<ProtectYourPC>3</ProtectYourPC>"))
    }

    @Test
    fun replacesExistingAutounattendFileCaseInsensitively() {
        val existing = ExtractableIsoFile("AUTOUNATTEND.XML", 4L, reader = { _, _, _, _ -> 0 })
        val other = ExtractableIsoFile("sources/boot.wim", 10L, reader = { _, _, _, _ -> 0 })
        val result = WindowsUnattendGenerator.applyToFiles(
            listOf(existing, other),
            WindowsCustomizationOptions(bypassHardwareRequirements = true),
        )
        assertEquals(2, result.size)
        val injected = result.single { it.path.equals("autounattend.xml", ignoreCase = true) }
        assertTrue(injected.size > 100L)
    }

    @Test
    fun injectsAutounattendIntoFat32WindowsExtraction() {
        val iso = MinimalIso9660Image()
            .file("bootmgr", byteArrayOf(0x42, 0x4f, 0x4f, 0x54))
            .file("sources/boot.wim", ByteArray(1024) { 0x11 })
            .file("sources/install.wim", ByteArray(1536) { 0x22 })
            .file("efi/boot/bootx64.efi", ByteArray(512) { 0x33 })
            .build()
        val device = InMemoryDevice(96L * 1024 * 1024)
        val options = WindowsCustomizationOptions(
            bypassHardwareRequirements = true,
            bypassOnlineAccount = true,
        )

        WindowsIsoExtractor(device, customizationOptions = options).write(
            source = ByteArraySeekableByteSource(iso),
            imageName = "Win11_24H2_English_x64.iso",
        ) {}

        val fat = Fat32Image(device.bytes)
        val unattend = fat.readFile("AUTOUNATTEND.XML")
        val xml = unattend.toString(Charsets.UTF_8)
        assertTrue(xml.contains("BypassTPMCheck"))
        assertTrue(xml.contains("BypassNRO"))
    }

    private class InMemoryDevice(override val sizeBytes: Long) : SeekableBlockDevice {
        override val blockSize: Int = 512
        val bytes = ByteArray(sizeBytes.toInt())
        private var pos = 0

        override fun seek(byteOffset: Long) {
            pos = byteOffset.toInt()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            bytes.copyInto(buffer, offset, pos, pos + length)
            pos += length
            return length
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            buffer.copyInto(bytes, pos, offset, offset + length)
            pos += length
        }

        override fun flush() = Unit

        override fun close() = Unit
    }
}
