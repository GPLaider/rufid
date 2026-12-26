package io.github.rufid.download

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.RawImageWriter
import io.github.rufid.core.SeekableBlockDevice
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale

class HtmlLandingPageException(message: String) : IOException(message)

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
        cancellationToken.throwIfCancelled()
        return withFullHttpResponse(url, connectTimeout = 15_000, readTimeout = 30_000) { connection ->
            if (isHtmlContentType(connection.contentType)) {
                throw HtmlLandingPageException("URL returned an HTML page, not an image.")
            }
            val contentLength = connection.contentLengthLong.coerceAtLeast(0L)
            if (contentLength > blockDevice.sizeBytes) {
                throw IOException("Download is larger than target device: download=$contentLength target=${blockDevice.sizeBytes}")
            }

            connection.getInputStream().use { raw ->
                val input = BufferedInputStream(raw, INPUT_BUFFER_SIZE)
                val probe = peek(input, cancellationToken)
                if (looksLikeHtml(probe)) {
                    throw HtmlLandingPageException("URL returned an HTML page, not an image.")
                }
                cancellationToken.throwIfCancelled()
                val writer = RawImageWriter(blockDevice)
                if (expected == null) {
                    return writer.writeCounting(input, contentLength, cancellationToken, onProgress)
                }

                val digest = MessageDigest.getInstance("SHA-256")
                val digestInput = DigestInputStream(input, digest)
                var deferredFinished: Progress? = null
                val written = writer.writeCounting(digestInput, contentLength, cancellationToken) { progress ->
                    if (progress.phase == Progress.Phase.Finished) {
                        deferredFinished = progress
                    } else {
                        onProgress(progress)
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(expected, ignoreCase = true)) {
                    throw IOException(
                        "SHA-256 mismatch: downloaded image does not match the expected checksum. " +
                            "expected=$expected actual=$actual",
                    )
                }
                onProgress(deferredFinished ?: Progress(written, contentLength, Progress.Phase.Finished))
                return written
            }
        }
    }

    companion object {
        private const val PROBE_LIMIT = 512
        private const val INPUT_BUFFER_SIZE = 8192
        private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")
        private const val DOCTYPE_PREFIX = "<!doctype html"
        private const val HTML_PREFIX = "<html"
        private const val COMMENT_PREFIX = "<!--"

        fun normalizeSha256(value: String?): String? {
            val trimmed = value?.trim()?.filterNot { it == ' ' || it == ':' }.orEmpty()
            if (trimmed.isEmpty()) return null
            require(SHA256_HEX.matches(trimmed)) {
                "SHA-256 checksum must be 64 hexadecimal characters."
            }
            return trimmed.lowercase()
        }

        internal fun isHtmlContentType(contentType: String?): Boolean {
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
            return mime == "text/html" || mime == "application/xhtml+xml"
        }

        internal fun looksLikeHtml(bytes: ByteArray): Boolean {
            var start = 0
            if (bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte()
            ) {
                start = 3
            }
            start = skipAsciiWhitespace(bytes, start)
            while (matchesPrefix(bytes, start, COMMENT_PREFIX)) {
                val commentEnd = findCommentEnd(bytes, start + COMMENT_PREFIX.length)
                if (commentEnd < 0) return false
                start = skipAsciiWhitespace(bytes, commentEnd)
            }
            if (matchesPrefix(bytes, start, DOCTYPE_PREFIX)) {
                val next = start + DOCTYPE_PREFIX.length
                return next == bytes.size || isTagBoundary(bytes[next])
            }
            if (matchesPrefix(bytes, start, HTML_PREFIX)) {
                val next = start + HTML_PREFIX.length
                return next == bytes.size || isTagBoundary(bytes[next])
            }
            return false
        }

        internal fun peek(input: InputStream, cancellationToken: CancellationToken): ByteArray {
            input.mark(PROBE_LIMIT)
            val buffer = ByteArray(PROBE_LIMIT)
            var total = 0
            try {
                while (total < PROBE_LIMIT) {
                    cancellationToken.throwIfCancelled()
                    val count = input.read(buffer, total, PROBE_LIMIT - total)
                    cancellationToken.throwIfCancelled()
                    if (count <= 0) break
                    total += count
                }
            } finally {
                input.reset()
            }
            return if (total == buffer.size) buffer else buffer.copyOf(total)
        }

        private fun skipAsciiWhitespace(bytes: ByteArray, start: Int): Int {
            var index = start
            while (index < bytes.size && isAsciiWhitespace(bytes[index])) index++
            return index
        }

        private fun findCommentEnd(bytes: ByteArray, from: Int): Int {
            val dash = '-'.code.toByte()
            val end = '>'.code.toByte()
            var index = from
            while (index + 2 < bytes.size) {
                if (bytes[index] == dash && bytes[index + 1] == dash && bytes[index + 2] == end) {
                    return index + 3
                }
                index++
            }
            return -1
        }

        private fun isAsciiWhitespace(value: Byte): Boolean {
            val c = value.toInt() and 0xff
            return c == 0x20 || c == 0x09 || c == 0x0A || c == 0x0D || c == 0x0C
        }

        private fun isTagBoundary(value: Byte): Boolean {
            val c = value.toInt() and 0xff
            return isAsciiWhitespace(value) || c == '>'.code || c == '/'.code
        }

        private fun matchesPrefix(bytes: ByteArray, start: Int, literal: String): Boolean {
            if (bytes.size - start < literal.length) return false
            for (i in literal.indices) {
                val expected = literal[i].code
                val raw = bytes[start + i].toInt() and 0xff
                val actual = if (raw in 'A'.code..'Z'.code) raw + 32 else raw
                if (actual != expected) return false
            }
            return true
        }
    }
}
