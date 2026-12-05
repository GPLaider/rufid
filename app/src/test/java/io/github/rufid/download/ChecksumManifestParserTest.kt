package io.github.rufid.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChecksumManifestParserTest {

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    @Test
    fun parsesGnuCoreutilsAndStarManifest() {
        val manifest = """
            # Release checksums
            $hashA *ubuntu-26.04-desktop-amd64.iso
            $hashB  ./ubuntu-26.04-live-server-amd64.iso
        """.trimIndent()

        assertEquals(hashA, ChecksumManifestParser.resolveSha256ForImage(manifest, "ubuntu-26.04-desktop-amd64.iso"))
        assertEquals(hashB, ChecksumManifestParser.resolveSha256ForImage(manifest, "ubuntu-26.04-live-server-amd64.iso"))
        assertNull(ChecksumManifestParser.resolveSha256ForImage(manifest, "other.iso"))
    }

    @Test
    fun parsesBsdStyleManifest() {
        val manifest = "SHA256 (archlinux-2026.06.01-x86_64.iso) = ${hashA.uppercase()}\n"
        assertEquals(hashA, ChecksumManifestParser.resolveSha256ForImage(manifest, "archlinux-2026.06.01-x86_64.iso"))
    }

    @Test
    fun parsesSingleBareHashFile() {
        assertEquals(hashB, ChecksumManifestParser.resolveSha256ForImage("  ${hashB.uppercase()}  \n", "anything.iso"))
    }

    @Test
    fun fetchesManifestFromFileUrl() {
        val file = File.createTempFile("rufid-sums", ".txt")
        file.deleteOnExit()
        file.writeText("$hashA  openSUSE-Tumbleweed-DVD-x86_64-Current.iso\n")

        val resolved = ChecksumManifestParser.fetchSha256ForImage(
            checksumUrl = file.toURI().toURL().toString(),
            imageUrl = "https://download.opensuse.org/tumbleweed/iso/openSUSE-Tumbleweed-DVD-x86_64-Current.iso",
        )
        assertEquals(hashA, resolved)
    }
}
