package io.github.rufid.download

import io.github.rufid.core.Progress
import io.github.rufid.core.RawImageWriter
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.CancellationToken
import java.io.IOException
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest

class DirectDownloadWriter(
    private val blockDevice: SeekableBlockDevice,
) {
    fun write(
        url: String,
        expectedSha256: String? = null,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit,
    ): Long {
        val expected = normalizeSha256(expectedSha256)
        val connection = URL(url).openConnection()
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        val contentLength = connection.contentLengthLong.coerceAtLeast(0L)
        if (contentLength > blockDevice.sizeBytes) {
            throw IOException("Download is larger than target device: download=$contentLength target=${blockDevice.sizeBytes}")
        }

        connection.getInputStream().use { input ->
            if (expected == null) {
                RawImageWriter(blockDevice).write(input, contentLength, cancellationToken, onProgress)
            } else {
                val digest = MessageDigest.getInstance("SHA-256")
                val digestInput = DigestInputStream(input, digest)
                RawImageWriter(blockDevice).write(digestInput, contentLength, cancellationToken, onProgress)
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(expected, ignoreCase = true)) {
                    throw IOException(
                        "SHA-256 mismatch: downloaded image does not match the expected checksum. " +
                            "expected=$expected actual=$actual",
                    )
                }
            }
        }
        return contentLength
    }

    companion object {
        private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")

        fun normalizeSha256(value: String?): String? {
            val trimmed = value?.trim()?.filterNot { it == ' ' || it == ':' }.orEmpty()
            if (trimmed.isEmpty()) return null
            require(SHA256_HEX.matches(trimmed)) {
                "SHA-256 checksum must be 64 hexadecimal characters."
            }
            return trimmed.lowercase()
        }
    }
}
