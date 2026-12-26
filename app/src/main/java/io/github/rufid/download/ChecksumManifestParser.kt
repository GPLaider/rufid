package io.github.rufid.download

import java.io.ByteArrayOutputStream

/**
 * Parses standard Linux/BSD release checksum manifests (`SHA256SUMS`,
 * `sha256sum.txt`, single-file `.sha256`) to extract the SHA-256 hex digest
 * for a given image filename.
 */
object ChecksumManifestParser {
    private const val MAX_MANIFEST_BYTES = 512 * 1024
    private val GNU_LINE = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")
    private val BSD_LINE = Regex("""^SHA256\s*\((.+)\)\s*=\s*([0-9a-fA-F]{64})$""", RegexOption.IGNORE_CASE)
    private val BARE_HEX = Regex("""^([0-9a-fA-F]{64})$""")

    fun resolveSha256ForImage(manifestText: String, targetFileName: String): String? {
        val wantedBase = baseName(targetFileName)
        if (wantedBase.isEmpty()) return null

        val nonEmptyLines = manifestText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()

        for (line in nonEmptyLines) {
            GNU_LINE.matchEntire(line)?.let { match ->
                val hash = match.groupValues[1].lowercase()
                val file = baseName(match.groupValues[2].trim())
                if (file.equals(wantedBase, ignoreCase = true)) {
                    return hash
                }
            }
            BSD_LINE.matchEntire(line)?.let { match ->
                val file = baseName(match.groupValues[1].trim())
                val hash = match.groupValues[2].lowercase()
                if (file.equals(wantedBase, ignoreCase = true)) {
                    return hash
                }
            }
        }

        if (nonEmptyLines.size == 1) {
            BARE_HEX.matchEntire(nonEmptyLines.first())?.let { match ->
                return match.groupValues[1].lowercase()
            }
        }
        return null
    }

    fun fetchSha256ForImage(checksumUrl: String, imageUrl: String): String? {
        val fileName = baseName(imageUrl.substringBefore('?').substringBefore('#'))
        if (fileName.isEmpty()) return null
        return withFullHttpResponse(checksumUrl, connectTimeout = 10_000, readTimeout = 15_000) { connection ->
            val out = ByteArrayOutputStream()
            connection.getInputStream().use { input ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_MANIFEST_BYTES) return@withFullHttpResponse null
                    out.write(buf, 0, n)
                }
            }
            val text = out.toString(Charsets.UTF_8.name())
            resolveSha256ForImage(text, fileName)
        }
    }

    private fun baseName(path: String): String =
        path.replace('\\', '/')
            .trim()
            .removePrefix("./")
            .substringAfterLast('/')
}
