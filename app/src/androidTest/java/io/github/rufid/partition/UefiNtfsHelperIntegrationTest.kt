package io.github.rufid.partition

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rufid.core.SeekableBlockDevice
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.RandomAccessFile
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class UefiNtfsHelperIntegrationTest {
    @Test
    fun writesAndReadsBackPinnedUefiNtfsHelperImage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val helper = context.assets.open(HELPER_ASSET).use { it.readBytes() }
        val output = context.filesDir.resolve("uefi-ntfs-qa.img")
        output.delete()

        val device = FileBlockDevice(output, DEVICE_SIZE)
        try {
            val layout = UefiNtfsRuntimeWriter(device, payloadSource = { helper }).write()
            val readBack = ByteArray(helper.size)
            device.seek(layout.helperStartSector * layout.sectorSize)
            assertEquals(helper.size, device.read(readBack, 0, readBack.size))
            assertArrayEquals(helper, readBack)
        } finally {
            device.close()
            output.delete()
        }
    }

    @Test
    fun packagedHelperHashAndSignedPayloadMatchKnownReference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val helper = context.assets.open(HELPER_ASSET).use { it.readBytes() }
        val modifiedHelper = helper.clone().also { bytes ->
            bytes[0] = (bytes[0].toInt() xor 0x01).toByte()
        }
        val actualHash = sha256(helper)
        val sidecarHash = readSidecarHash(context)
        assertEquals("Packaged helper must match its .sha256 sidecar.", sidecarHash, actualHash)

        val expectedSourceOverride = InstrumentationRegistry.getArguments()
            .getString("expectedSourceSha256")
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
        if (expectedSourceOverride != null) {
            require(HEX_SHA256.matches(expectedSourceOverride)) {
                "expectedSourceSha256 must be a 64-character hex SHA-256: $expectedSourceOverride"
            }
            assertEquals(
                "Packaged helper must match explicit expectedSourceSha256.",
                expectedSourceOverride,
                actualHash,
            )
        }

        val verifier = UefiNtfsSecureBootVerifier()
        when (actualHash) {
            in SOURCE_BUILT_HELPER_HASHES -> assertFalse(
                "Source-built unsigned UEFI:NTFS helper must not be accepted as a signed payload.",
                verifier.matchesPinnedSignedPayload(helper, UefiArchitecture.X64),
            )
            LEGACY_SIGNED_HELPER_SHA256 -> assertTrue(
                "Unmodified legacy signed X64 UEFI:NTFS helper must remain accepted.",
                verifier.matchesPinnedSignedPayload(helper, UefiArchitecture.X64),
            )
            else -> {
                require(expectedSourceOverride != null) {
                    "Unknown packaged UEFI:NTFS helper SHA-256 $actualHash; expected source-built " +
                        "$SOURCE_BUILT_HELPER_HASHES, legacy signed $LEGACY_SIGNED_HELPER_SHA256, " +
                        "or explicit expectedSourceSha256 for an alternate source toolchain."
                }
                assertFalse(
                    "Alternate source-built UEFI:NTFS helper must not be accepted as a signed payload.",
                    verifier.matchesPinnedSignedPayload(helper, UefiArchitecture.X64),
                )
            }
        }
        assertFalse(
            "Changed UEFI:NTFS helper must be rejected by the signed payload verifier.",
            verifier.matchesPinnedSignedPayload(modifiedHelper, UefiArchitecture.X64),
        )
    }

    @Test
    fun writesAndReadsBackGptAtProductionImageSize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val helper = context.assets.open("payloads/uefi/uefi-ntfs.img").use { it.readBytes() }
        val output = context.filesDir.resolve("uefi-ntfs-gpt-large-qa.img")
        output.delete()

        val device = FileBlockDevice(output, PRODUCTION_IMAGE_SIZE)
        try {
            val layout = UefiNtfsRuntimeWriter(
                blockDevice = device,
                mode = UefiNtfsPartitionTableMode.Gpt,
                payloadSource = { helper },
            ).write()
            assertEquals(UefiNtfsPartitionTableMode.Gpt, layout.mode)
            assertEquals(PRODUCTION_IMAGE_SIZE / 512L - 34L, layout.gptLastUsableLba)
        } finally {
            device.close()
            output.delete()
        }
    }

    private fun readSidecarHash(context: Context): String {
        val raw = context.assets.open("$HELPER_ASSET.sha256").bufferedReader().use { it.readText() }
        val hash = raw.trim().split(Regex("\\s+"), limit = 2).first().lowercase()
        require(HEX_SHA256.matches(hash)) {
            "Malformed UEFI:NTFS SHA-256 sidecar: $raw"
        }
        return hash
    }

    private fun sha256(payload: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

    private class FileBlockDevice(file: java.io.File, override val sizeBytes: Long) : SeekableBlockDevice {
        override val blockSize: Int = 512
        private val file = RandomAccessFile(file, "rw").also { it.setLength(sizeBytes) }

        override fun seek(byteOffset: Long) = file.seek(byteOffset)

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = file.read(buffer, offset, length)

        override fun write(buffer: ByteArray, offset: Int, length: Int) = file.write(buffer, offset, length)

        override fun flush() = file.fd.sync()

        override fun close() = file.close()
    }

    private companion object {
        const val HELPER_ASSET = "payloads/uefi/uefi-ntfs.img"
        // Ubuntu 24.04, MinGW-w64 GCC 13, with the Win32 and POSIX thread models.
        val SOURCE_BUILT_HELPER_HASHES = setOf(
            "a8d7a37226a6b45a8c36f4e8a0c51bc9d832c7c5770c05071385e8132eda4e37",
            "756240016b0e07325a9165a372f7755dee90bdf5b8525240a8f5d4ffa76c3166",
        )
        const val LEGACY_SIGNED_HELPER_SHA256 = "72683fa1250eeea772d3399277b434d4e55ba8dd0dc926e52d817e701fc2eb9e"
        val HEX_SHA256 = Regex("[0-9a-f]{64}")
        const val DEVICE_SIZE = 64L * 1024L * 1024L
        const val PRODUCTION_IMAGE_SIZE = 12L * 1024L * 1024L * 1024L
    }
}
