package io.github.rufid.core

object ByteFormatter {
    private val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")

    sealed class ImageSizeIssue {
        abstract val direct: Boolean
        abstract val minimumBytes: Long
        val minimumMebibytes: Long get() = minimumBytes / 1048576L

        data class UnknownSize(override val direct: Boolean, override val minimumBytes: Long) : ImageSizeIssue()
        data class TooSmall(
            override val direct: Boolean,
            override val minimumBytes: Long,
            val missingBytes: Long,
        ) : ImageSizeIssue()
    }

    sealed class ImageSizeText {
        data object Unknown : ImageSizeText()
        data class Bytes(val formatted: String, val exactBytes: Long?) : ImageSizeText()
    }

    // Image eligibility is byte-exact. A rounded 24.0 MiB can still be too small.
    fun imageSize(bytes: Long): String = when (val text = imageSizeText(bytes)) {
        ImageSizeText.Unknown -> "Unknown size"
        is ImageSizeText.Bytes -> if (text.exactBytes == null) text.formatted
            else "${text.formatted}\n${text.exactBytes} bytes"
    }

    fun imageSizeText(bytes: Long): ImageSizeText = when {
        bytes < 0L -> ImageSizeText.Unknown
        bytes < 1024L -> ImageSizeText.Bytes(format(bytes), null)
        else -> ImageSizeText.Bytes(format(bytes), bytes)
    }

    fun imageSizeIssue(bytes: Long, direct: Boolean, largeWrites: Boolean): String? =
        imageSizeIssueDetail(bytes, direct, largeWrites)?.let { issue ->
            val requirement = if (issue.direct)
                "Direct mode requires a known-size, uncompressed RAW image of at least ${issue.minimumMebibytes} MiB."
            else
                "8 MiB writes require a known-size RAW image of at least ${issue.minimumMebibytes} MiB."
            when (issue) {
                is ImageSizeIssue.UnknownSize ->
                    "$requirement The file provider did not report a size."
                is ImageSizeIssue.TooSmall ->
                    "$requirement Selected file is " +
                        if (issue.missingBytes == 1L) "1 byte short." else "${issue.missingBytes} bytes short."
            }
        }

    fun imageSizeIssueDetail(bytes: Long, direct: Boolean, largeWrites: Boolean): ImageSizeIssue? {
        if (!direct && !largeWrites) return null
        val minimum = (if (direct) 24L else 8L) * 1024L * 1024L
        if (bytes >= minimum) return null
        return if (bytes < 0L) ImageSizeIssue.UnknownSize(direct, minimum)
            else ImageSizeIssue.TooSmall(direct, minimum, minimum - bytes)
    }

    fun format(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit += 1
        }
        return "%.1f %s".format(value, units[unit])
    }
}
