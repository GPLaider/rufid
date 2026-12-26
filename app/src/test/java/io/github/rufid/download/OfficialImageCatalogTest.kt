package io.github.rufid.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialImageCatalogTest {
    private val images = OfficialImageCatalog.current

    @Test
    fun onlyUbuntuAndMintAreDirectDownloads() {
        val directNames = images.filter { it.directImageUrl != null }.map { it.name }
        assertEquals(listOf("Ubuntu Desktop", "Linux Mint Cinnamon"), directNames)
    }

    @Test
    fun directImagesPairWithSha256Manifests() {
        images.forEach { image ->
            assertTrue(
                image.name,
                (image.directImageUrl != null) == (image.checksumUrl != null),
            )
        }
        val checksumUrls = images.mapNotNull { it.checksumUrl }
        assertEquals(
            listOf(
                "https://releases.ubuntu.com/26.04/SHA256SUMS",
                "https://mirrors.edge.kernel.org/linuxmint/stable/22.3/sha256sum.txt",
            ),
            checksumUrls,
        )
    }

    @Test
    fun officialPagesUseHttps() {
        images.forEach { image ->
            assertTrue(image.name, image.pageUrl.startsWith("https://"))
        }
    }

    @Test
    fun pageOnlyEntriesNeverExposeHtmlAsImage() {
        val pageOnly = images.filter { it.directImageUrl == null }.map { it.name }.toSet()
        assertEquals(
            setOf(
                "Windows 11",
                "Fedora Workstation",
                "Debian netinst",
                "Arch Linux",
                "openSUSE Tumbleweed",
                "Alpine Linux Standard",
                "SystemRescue",
                "GParted Live",
                "Clonezilla Live",
                "Memtest86+ (GPL)",
            ),
            pageOnly,
        )
        images.forEach { image ->
            val direct = image.directImageUrl
            if (direct == null) {
                assertNull(image.name, image.checksumUrl)
            } else {
                assertTrue(image.name, direct.startsWith("https://"))
                val path = direct.substringBefore('?').lowercase()
                assertFalse(image.name, path.endsWith(".html") || path.endsWith(".htm"))
                assertTrue(image.name, direct != image.pageUrl)
            }
        }
    }
}
