package io.github.rufid.core

import io.github.rufid.windows.WindowsIsoPlan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IsoExtractionPlanTest {
    @Test
    fun recoveryMediaNeedsItsOwnExplicitFat32Mode() {
        for ((sdi, wim) in listOf(
            "boot/boot.sdi" to "sources/boot.wim",
            "SSTR/BOOT.SDI" to "SSTR/Recovery11x64.wim",
        )) {
            val image = MinimalIso9660Image()
                .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(1))
                .file("EFI/MICROSOFT/BOOT/BCD.", byteArrayOf(2))
                .file(sdi, byteArrayOf(3))
                .file(wim, byteArrayOf(4))
                .build()
            val plan = IsoImageReader.plan(ByteArraySeekableByteSource(image), "custom.iso")
            assertEquals(IsoWriteMode.WinPeFat32, plan.recommendedMode)
            assertEquals(IsoExtractionSupport.WinPe, plan.support)
            assertFalse(plan.requiresWimSplit)
            assertThrows(UnsupportedOperationException::class.java) {
                WindowsMediaIso.read(ByteArraySeekableByteSource(image), "installer.iso")
            }
        }
    }

    @Test
    fun recoveryReaderPreservesJolietPathsAndHandlesPartialReads() {
        val image = MinimalIso9660Image()
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(1))
            .file("EFI/Microsoft/Boot/BCD", byteArrayOf(2))
            .file("SSTR/boot.sdi", byteArrayOf(3))
            .file("SSTR/Recovery11x64.wim", byteArrayOf(4, 5, 6))
            .build(joliet = true)
        val source = shortReads(image)
        assertEquals(IsoExtractionSupport.WinPe, IsoImageReader.plan(source, "media.iso").support)
        val file = WindowsMediaIso.read(source, "media.iso", IsoExtractionSupport.WinPe)
            .files.single { it.path.equals("SSTR/Recovery11x64.wim", ignoreCase = true) }
        val bytes = ByteArray(3)
        assertEquals(3, file.readAt(0, bytes, 0, 3))
        assertArrayEquals(byteArrayOf(4, 5, 6), bytes)
    }

    @Test
    fun recoveryReaderDoesNotSkipDataBetweenUdfExtentsOrAcceptMissingData() {
        fun files(size: Long) = IsoImageReader.listFiles(
            shortReads(MinimalUdfImage(size, splitFileExtents = true).build()),
            forWinPe = true,
        )
        val file = files(3).single { it.path == "sources/install.wim" }
        val bytes = ByteArray(3)
        assertEquals(3, file.readAt(0, bytes, 0, 3))
        assertArrayEquals("WIM".encodeToByteArray(), bytes)
        assertThrows(IllegalArgumentException::class.java) { files(4) }
    }

    @Test
    fun recoveryReaderOnlyCopiesRecordedUdfExtents() {
        for (longDescriptor in listOf(false, true)) {
            fun files(type: Int) = IsoImageReader.listFiles(
                ByteArraySeekableByteSource(MinimalUdfImage(3).withWimExtent(type, longDescriptor)),
                forWinPe = true,
            )
            assertEquals(3L, files(0).single { it.path == "sources/install.wim" }.size)
            for (type in 1..3) {
                assertThrows(IllegalArgumentException::class.java) { files(type) }
            }
        }
    }

    private fun shortReads(image: ByteArray): SeekableByteSource = object : SeekableByteSource {
        val source = ByteArraySeekableByteSource(image)
        override val sizeBytes = source.sizeBytes
        override fun readAt(byteOffset: Long, buffer: ByteArray, offset: Int, length: Int): Int =
            source.readAt(byteOffset, buffer, offset, minOf(1, length))
    }

    @Test
    fun winPeDoesNotAcceptPartialMixedOversizedOrAmbiguousLayouts() {
        val files = listOf("efi/boot/bootx64.efi", "efi/microsoft/boot/bcd", "boot/boot.sdi", "sources/boot.wim")
            .map { IsoFileEntry(it, 100) }
        fun rejects(entries: List<IsoFileEntry>) {
            val plan = IsoExtractionPlanner.plan("WinPE.iso", entries)
            assertFalse(entries.toString(), plan.support == IsoExtractionSupport.WinPe)
        }
        for (file in files) {
            rejects(files - file)
            rejects(files - file + file.copy(size = 0))
            rejects(files + file.copy(path = file.path.uppercase()))
        }
        rejects(files.map { if (it.path.startsWith("efi/")) it.copy(path = " ${it.path}") else it })
        rejects(files.dropLast(1) + IsoFileEntry("SSTR/example.wim", 20))
        rejects(files.take(2) + listOf(IsoFileEntry("SSTR/boot.sdi", 1), IsoFileEntry("SSTR/tools/other.wim", 1)))
        rejects(files + IsoFileEntry("TOOLS/LARGE.BIN", WindowsIsoPlan.FAT32_MAX_FILE_SIZE + 1))
        for (name in listOf("install.wim", "install.esd", "install.swm", "install2.swm")) {
            rejects(files + IsoFileEntry("sources/$name", 100))
        }
        val maxFile = files + IsoFileEntry("data.bin", WindowsIsoPlan.FAT32_MAX_FILE_SIZE)
        assertEquals(IsoExtractionSupport.WinPe, IsoExtractionPlanner.plan("disk.iso", maxFile).support)
    }

    @Test
    fun recognizesIso9660BootManagerWithAnEmptyExtension() {
        val iso = MinimalIso9660Image()
            .file("BOOTMGR.", byteArrayOf(1)) // The directory record is BOOTMGR.;1.
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(2))
            .file("SOURCES/INSTALL.WIM", byteArrayOf(3))
            .build()
        val source = ByteArraySeekableByteSource(iso)

        assertEquals(
            listOf("bootmgr", "efi/boot/bootx64.efi", "sources/install.wim"),
            IsoImageReader.listFiles(source).map { it.path },
        )
        assertEquals(IsoExtractionSupport.WindowsInstaller, IsoImageReader.plan(source, "setup.iso").support)
    }

    @Test
    fun reportsOnlyTheMissingWindowsPathsRegardlessOfImageName() {
        val bootOnly = MinimalIso9660Image()
            .file("EFI/BOOT/BOOTX64.EFI", byteArrayOf(1))
            .file("SOURCES/BOOT.WIM", byteArrayOf(2))
            .build()
        val error = assertThrows(UnsupportedOperationException::class.java) {
            WindowsMediaIso.read(ByteArraySeekableByteSource(bootOnly), "Win11.iso") { plan ->
                assertEquals(
                    listOf(WindowsInstallerRequirement.BootManager, WindowsInstallerRequirement.InstallImage),
                    plan.missingWindowsFiles,
                )
                "Missing installer files"
            }
        }
        assertEquals("Missing installer files", error.message)
    }

    @Test
    fun installerCheckHandlesEitherInstallImageAndMixedPathSeparators() {
        for (name in listOf("INSTALL.WIM", "INSTALL.ESD")) {
            val files = listOf(IsoFileEntry("/BootMgr", 1), IsoFileEntry("Sources\\$name", 2))
            val missing = IsoExtractionPlanner.plan("custom.iso", files)
            assertEquals(listOf(WindowsInstallerRequirement.X64Loader), missing.missingWindowsFiles)
            val installer = IsoExtractionPlanner.plan("custom.iso", files + IsoFileEntry("EFI/Boot/BootX64.efi", 3))
            assertEquals(IsoExtractionSupport.WindowsInstaller, installer.support)
            assertTrue(installer.missingWindowsFiles.isEmpty())
            assertEquals("Sources\\$name", installer.installImagePath)
        }
    }

    @Test
    fun windowsInstallerIsoRequiresWimSplitWhenInstallWimExceedsFat32Limit() {
        val plan = IsoExtractionPlanner.plan(
            imageName = "Win11_English_x64.iso",
            entries = listOf(
                IsoFileEntry("bootmgr", 415_000),
                IsoFileEntry("efi/boot/bootx64.efi", 1_500_000),
                IsoFileEntry("sources/install.wim", WindowsIsoPlan.FAT32_MAX_FILE_SIZE + 1),
            ),
        )

        assertEquals(IsoExtractionSupport.WindowsInstaller, plan.support)
        assertEquals(IsoWriteMode.WindowsFat32, plan.recommendedMode)
        assertEquals("FAT32 UEFI installer", plan.targetLayout)
        assertTrue(plan.requiresWimSplit)
        assertTrue(plan.summaryLines().any { it.contains("install.wim split required: yes") })
    }

    @Test
    fun unknownIsoFallsBackToRawImageRecommendation() {
        val plan = IsoExtractionPlanner.plan(
            imageName = "debian-13.5.0-amd64-netinst.iso",
            entries = listOf(
                IsoFileEntry("efi/boot/bootx64.efi", 1_500_000),
                IsoFileEntry("install.amd/vmlinuz", 8_000_000),
            ),
        )

        assertEquals(IsoExtractionSupport.Unsupported, plan.support)
        assertEquals(IsoWriteMode.RawImage, plan.recommendedMode)
        assertEquals("Use Raw image mode.", plan.recommendation)
        assertTrue(plan.summaryLines().any { it.contains("ISO extraction not supported") })
    }

    @Test
    fun isoWriteMessagesNameCurrentModeAndFollowUpChecks() {
        val notice = IsoExtractionPlanner.preWriteNotice("Win11_English_x64.iso")
        val finished = IsoExtractionPlanner.rawWriteFinishedMessage("debian-13.5.0-amd64-netinst.iso")

        assertTrue(notice?.contains("never fall back to raw writing") == true)
        assertTrue(notice?.contains("explicit Windows write method") == true)
        assertTrue(finished.contains("Raw image write finished"))
        assertTrue(finished.contains("Verify or Inspect USB"))
        assertTrue(finished.contains("format or repair raw ISO media"))
    }
}
