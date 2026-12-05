package io.github.rufid.health

import io.github.rufid.core.CancellationToken
import io.github.rufid.core.Progress
import io.github.rufid.core.SeekableBlockDevice
import java.io.File
import java.io.RandomAccessFile

enum class RescueSpanStatus(val code: Char) {
    Untried('?'),
    NonTrimmed('*'),
    BadSector('-'),
    Finished('+');

    companion object {
        fun fromCode(code: Char): RescueSpanStatus =
            entries.firstOrNull { it.code == code } ?: Untried
    }
}

data class RescueSpan(
    val startSector: Long,
    val sectorCount: Long,
    val status: RescueSpanStatus,
) {
    val endSectorExclusive: Long get() = startSector + sectorCount
}

/**
 * Human-readable mapfile format compatible with resuming interrupted rescue
 * copies across sessions.
 */
data class RescueMapfile(
    val totalSectors: Long,
    val blockSize: Int,
    val spans: MutableList<RescueSpan>,
) {
    fun serialize(): String = buildString {
        appendLine("# Rufid Rescue Mapfile v1")
        appendLine("# totalSectors=$totalSectors blockSize=$blockSize")
        for (s in spans) {
            appendLine("${s.startSector}\t${s.sectorCount}\t${s.status.code}")
        }
    }

    fun countByStatus(status: RescueSpanStatus): Long =
        spans.filter { it.status == status }.sumOf { it.sectorCount }

    fun coalesce() {
        if (spans.size <= 1) return
        spans.sortBy { it.startSector }
        val merged = mutableListOf<RescueSpan>()
        for (s in spans) {
            if (s.sectorCount <= 0L) continue
            val prev = merged.lastOrNull()
            if (prev != null && prev.status == s.status && prev.endSectorExclusive == s.startSector) {
                merged[merged.lastIndex] = prev.copy(sectorCount = prev.sectorCount + s.sectorCount)
            } else {
                merged += s
            }
        }
        spans.clear()
        spans.addAll(merged)
    }

    companion object {
        fun initial(totalSectors: Long, blockSize: Int): RescueMapfile =
            RescueMapfile(
                totalSectors = totalSectors,
                blockSize = blockSize,
                spans = mutableListOf(RescueSpan(0L, totalSectors, RescueSpanStatus.Untried)),
            )

        fun parse(text: String): RescueMapfile {
            var total = 0L
            var blockSize = 512
            val spans = mutableListOf<RescueSpan>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#")) {
                    if (line.contains("totalSectors=")) {
                        Regex("""totalSectors=(\d+)""").find(line)?.let { total = it.groupValues[1].toLong() }
                        Regex("""blockSize=(\d+)""").find(line)?.let { blockSize = it.groupValues[1].toInt() }
                    }
                    continue
                }
                val parts = line.split('\t', ' ').filter { it.isNotEmpty() }
                if (parts.size >= 3) {
                    spans += RescueSpan(
                        startSector = parts[0].toLong(),
                        sectorCount = parts[1].toLong(),
                        status = RescueSpanStatus.fromCode(parts[2][0]),
                    )
                }
            }
            if (total == 0L && spans.isNotEmpty()) {
                total = spans.maxOf { it.endSectorExclusive }
            }
            return RescueMapfile(total, blockSize, spans)
        }
    }
}

data class RescueCopyResult(
    val totalBytes: Long,
    val rescuedBytes: Long,
    val badBytes: Long,
    val remainingBytes: Long,
    val badSectorRanges: List<RescueSpan>,
)

/**
 * `ddrescue`-style resumable failing-drive imager.
 *
 * Strictly read-only on [sourceDevice]. Pass 1 copies large chunks and skips
 * failing regions (`NonTrimmed`) so healthy data is extracted first. Pass 2
 * narrows failing regions down to individual sectors, retrying failed sectors
 * and zero-filling unrecoverable spots in [destinationFile] while persisting
 * exact progress to [mapfile].
 */
class RescueCopier(
    private val sourceDevice: SeekableBlockDevice,
    private val chunkSectors: Int = 2048,
    private val sectorRetries: Int = 2,
) {
    fun rescue(
        destinationFile: File,
        mapfile: File,
        cancellationToken: CancellationToken = CancellationToken.None,
        onProgress: (Progress) -> Unit = {},
    ): RescueCopyResult {
        val blockSize = sourceDevice.blockSize
        val totalSectors = sourceDevice.sizeBytes / blockSize.toLong()
        val state = if (mapfile.isFile && mapfile.length() > 0L) {
            RescueMapfile.parse(mapfile.readText(Charsets.UTF_8))
        } else {
            RescueMapfile.initial(totalSectors, blockSize)
        }

        destinationFile.parentFile?.mkdirs()
        mapfile.parentFile?.mkdirs()

        RandomAccessFile(destinationFile, "rw").use { out ->
            if (out.length() < sourceDevice.sizeBytes) {
                out.setLength(sourceDevice.sizeBytes)
            }

            // Pass 1: Fast forward copy over Untried spans (skip errors to NonTrimmed)
            val fastBuf = ByteArray(chunkSectors.coerceAtLeast(1) * blockSize)
            val untriedSpans = state.spans.filter { it.status == RescueSpanStatus.Untried }.toList()
            for (span in untriedSpans) {
                var cursor = span.startSector
                val end = span.endSectorExclusive
                val newSpans = mutableListOf<RescueSpan>()
                while (cursor < end) {
                    cancellationToken.throwIfCancelled()
                    val n = minOf(chunkSectors.toLong(), end - cursor).toInt()
                    val ok = readInto(cursor, n, fastBuf, blockSize)
                    if (ok) {
                        out.seek(cursor * blockSize.toLong())
                        out.write(fastBuf, 0, n * blockSize)
                        newSpans += RescueSpan(cursor, n.toLong(), RescueSpanStatus.Finished)
                    } else {
                        newSpans += RescueSpan(cursor, n.toLong(), RescueSpanStatus.NonTrimmed)
                    }
                    cursor += n
                    val done = state.countByStatus(RescueSpanStatus.Finished) +
                        newSpans.filter { it.status == RescueSpanStatus.Finished }.sumOf { it.sectorCount }
                    onProgress(Progress(done * blockSize.toLong(), sourceDevice.sizeBytes, Progress.Phase.Writing))
                }
                replaceSpan(state, span, newSpans)
                persistMapfile(mapfile, state)
            }

            // Pass 2: Trim & scrape NonTrimmed spans sector-by-sector with retries
            val sectorBuf = ByteArray(blockSize)
            val zeroSector = ByteArray(blockSize)
            val nonTrimmed = state.spans.filter { it.status == RescueSpanStatus.NonTrimmed }.toList()
            for (span in nonTrimmed) {
                val newSpans = mutableListOf<RescueSpan>()
                var cursor = span.startSector
                val end = span.endSectorExclusive
                while (cursor < end) {
                    cancellationToken.throwIfCancelled()
                    var ok = false
                    repeat(sectorRetries.coerceAtLeast(1)) {
                        if (!ok && readInto(cursor, 1, sectorBuf, blockSize)) {
                            ok = true
                        }
                    }
                    out.seek(cursor * blockSize.toLong())
                    if (ok) {
                        out.write(sectorBuf, 0, blockSize)
                        newSpans += RescueSpan(cursor, 1L, RescueSpanStatus.Finished)
                    } else {
                        out.write(zeroSector, 0, blockSize)
                        newSpans += RescueSpan(cursor, 1L, RescueSpanStatus.BadSector)
                    }
                    cursor++
                    val finished = state.countByStatus(RescueSpanStatus.Finished) +
                        newSpans.filter { it.status == RescueSpanStatus.Finished }.sumOf { it.sectorCount }
                    onProgress(Progress(finished * blockSize.toLong(), sourceDevice.sizeBytes, Progress.Phase.Verifying))
                }
                replaceSpan(state, span, newSpans)
                persistMapfile(mapfile, state)
            }

            out.fd.sync()
        }

        val rescuedSectors = state.countByStatus(RescueSpanStatus.Finished)
        val badSectors = state.countByStatus(RescueSpanStatus.BadSector)
        val remainingSectors = (totalSectors - rescuedSectors - badSectors).coerceAtLeast(0L)
        onProgress(Progress(sourceDevice.sizeBytes, sourceDevice.sizeBytes, Progress.Phase.Finished))

        return RescueCopyResult(
            totalBytes = sourceDevice.sizeBytes,
            rescuedBytes = rescuedSectors * blockSize.toLong(),
            badBytes = badSectors * blockSize.toLong(),
            remainingBytes = remainingSectors * blockSize.toLong(),
            badSectorRanges = state.spans.filter { it.status == RescueSpanStatus.BadSector },
        )
    }

    private fun readInto(lba: Long, sectors: Int, buffer: ByteArray, blockSize: Int): Boolean =
        runCatching {
            sourceDevice.seek(lba * blockSize.toLong())
            sourceDevice.read(buffer, 0, sectors * blockSize) == sectors * blockSize
        }.getOrDefault(false)

    private fun replaceSpan(state: RescueMapfile, original: RescueSpan, replacements: List<RescueSpan>) {
        val idx = state.spans.indexOfFirst {
            it.startSector == original.startSector && it.sectorCount == original.sectorCount
        }
        if (idx >= 0) {
            state.spans.removeAt(idx)
            state.spans.addAll(idx, replacements)
        }
        state.coalesce()
    }

    private fun persistMapfile(file: File, state: RescueMapfile) {
        state.coalesce()
        file.writeText(state.serialize(), Charsets.UTF_8)
    }
}
