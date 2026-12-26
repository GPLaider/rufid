package io.github.rufid.download

import io.github.rufid.R

data class OfficialImage(
    val name: String,
    val releaseRes: Int,
    val noteRes: Int,
    val pageUrl: String,
    val directImageUrl: String?,
    val checksumUrl: String?,
)

object OfficialImageCatalog {
    val current: List<OfficialImage> = listOf(
        OfficialImage(
            name = "Windows 11",
            releaseRes = R.string.catalog_release_windows,
            noteRes = R.string.catalog_note_windows,
            pageUrl = "https://www.microsoft.com/en-us/software-download/windows11",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "Ubuntu Desktop",
            releaseRes = R.string.catalog_release_ubuntu,
            noteRes = R.string.catalog_note_ubuntu,
            pageUrl = "https://releases.ubuntu.com/26.04/",
            directImageUrl = "https://releases.ubuntu.com/26.04/ubuntu-26.04-desktop-amd64.iso",
            checksumUrl = "https://releases.ubuntu.com/26.04/SHA256SUMS",
        ),
        OfficialImage(
            name = "Fedora Workstation",
            releaseRes = R.string.catalog_release_fedora,
            noteRes = R.string.catalog_note_fedora,
            pageUrl = "https://fedoraproject.org/workstation/download/",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "Debian netinst",
            releaseRes = R.string.catalog_release_debian,
            noteRes = R.string.catalog_note_debian,
            pageUrl = "https://www.debian.org/download",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "Linux Mint Cinnamon",
            releaseRes = R.string.catalog_release_mint,
            noteRes = R.string.catalog_note_mint,
            pageUrl = "https://www.linuxmint.com/download.php",
            directImageUrl = "https://mirrors.edge.kernel.org/linuxmint/stable/22.3/linuxmint-22.3-cinnamon-64bit.iso",
            checksumUrl = "https://mirrors.edge.kernel.org/linuxmint/stable/22.3/sha256sum.txt",
        ),
        OfficialImage(
            name = "Arch Linux",
            releaseRes = R.string.catalog_release_arch,
            noteRes = R.string.catalog_note_arch,
            pageUrl = "https://archlinux.org/download/",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "openSUSE Tumbleweed",
            releaseRes = R.string.catalog_release_opensuse,
            noteRes = R.string.catalog_note_opensuse,
            pageUrl = "https://get.opensuse.org/tumbleweed/",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "Alpine Linux Standard",
            releaseRes = R.string.catalog_release_alpine,
            noteRes = R.string.catalog_note_alpine,
            pageUrl = "https://alpinelinux.org/downloads/",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "SystemRescue",
            releaseRes = R.string.catalog_release_systemrescue,
            noteRes = R.string.catalog_note_systemrescue,
            pageUrl = "https://www.system-rescue.org/Download/",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "GParted Live",
            releaseRes = R.string.catalog_release_gparted,
            noteRes = R.string.catalog_note_gparted,
            pageUrl = "https://gparted.org/download.php",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "Clonezilla Live",
            releaseRes = R.string.catalog_release_clonezilla,
            noteRes = R.string.catalog_note_clonezilla,
            pageUrl = "https://clonezilla.org/downloads.php",
            directImageUrl = null,
            checksumUrl = null,
        ),
        OfficialImage(
            name = "Memtest86+ (GPL)",
            releaseRes = R.string.catalog_release_memtest,
            noteRes = R.string.catalog_note_memtest,
            pageUrl = "https://memtest.org/",
            directImageUrl = null,
            checksumUrl = null,
        ),
    )
}
