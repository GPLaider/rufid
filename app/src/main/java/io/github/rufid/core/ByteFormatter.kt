package io.github.rufid.core

object ByteFormatter {
    private val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")

    // Image eligibility is byte-exact. A rounded 24.0 MiB can still be too small.
    fun imageSize(bytes: Long): String = when {
        bytes < 0L -> "Unknown size"
        bytes < 1024L -> format(bytes)
        else -> "${format(bytes)}\n$bytes bytes"
    }

    fun imageSizeIssue(bytes: Long, direct: Boolean, largeWrites: Boolean): String? {
        if (!direct && !largeWrites) return null
        val minimum = (if (direct) 24L else 8L) * 1024L * 1024L
        if (bytes >= minimum) return null
        val reason = if (direct) "Direct mode requires a known-size, uncompressed RAW image of at least 24 MiB."
            else "8 MiB writes require a known-size RAW image of at least 8 MiB."
        if (bytes < 0L) return "$reason The file provider did not report a size."
        val delta = minimum - bytes
        return "$reason Selected file is " + if (delta == 1L) "1 byte short." else "$delta bytes short."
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

