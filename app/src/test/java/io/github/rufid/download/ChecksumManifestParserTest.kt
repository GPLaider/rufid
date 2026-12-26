package io.github.rufid.download

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

    @Test
    fun returnsNullWhenManifestExceedsMaxBytesEvenIfFirstLineMatches() {
        val fileName = "big.iso"
        val manifest = StringBuilder("$hashA  $fileName\n")
        val padding = "# padding padding padding padding padding padding padding padding\n"
        while (manifest.length <= 512 * 1024 + 1024) manifest.append(padding)
        val body = manifest.toString().toByteArray()

        withHttpServer(HttpReply(200, body)) { baseUrl ->
            val resolved = ChecksumManifestParser.fetchSha256ForImage(
                checksumUrl = "$baseUrl/SHA256SUMS",
                imageUrl = "https://example.invalid/$fileName",
            )
            assertNull(resolved)
        }
    }

    @Test
    fun rejectsPartialHttpManifestResponse() {
        val body = "$hashA  ubuntu.iso\n".toByteArray()
        withHttpServer(HttpReply(206, body, contentRange = "bytes 0-${body.size - 1}/${body.size}")) { baseUrl ->
            val error = assertThrows(IOException::class.java) {
                ChecksumManifestParser.fetchSha256ForImage(
                    checksumUrl = "$baseUrl/SHA256SUMS",
                    imageUrl = "https://example.invalid/ubuntu.iso",
                )
            }
            assertEquals("Server returned partial content (HTTP 206).", error.message)
        }
    }
}
