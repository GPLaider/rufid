package io.github.rufid.core

object IsoImageReader {
    fun listFiles(source: SeekableByteSource, forWinPe: Boolean = false): List<ExtractableIsoFile> {
        UdfReader(source, validateFileExtents = forWinPe).listFiles()?.let { return it }
        val reader = Iso9660Reader(source)
        return reader.listFiles(preferJoliet = forWinPe).map { file ->
            ExtractableIsoFile(
                path = file.path,
                size = file.size,
                reader = { fileOffset, buffer, outputOffset, length ->
                    reader.readFile(file, buffer, fileOffset, outputOffset, length)
                },
            )
        }
    }

    fun plan(source: SeekableByteSource, imageName: String): IsoExtractionPlan =
        plan(listFiles(source, forWinPe = true), imageName)

    internal fun plan(files: List<ExtractableIsoFile>, imageName: String): IsoExtractionPlan =
        IsoExtractionPlanner.plan(imageName, files.map { IsoFileEntry(it.path, it.size) })
}

/** The file readers borrow the original source, which must stay open through the write. */
internal class WindowsMediaIso private constructor(
    val files: List<ExtractableIsoFile>,
    val plan: IsoExtractionPlan,
) {
    companion object {
        fun read(
            source: SeekableByteSource,
            imageName: String,
            expected: IsoExtractionSupport = IsoExtractionSupport.WindowsInstaller,
            unsupportedMessage: (IsoExtractionPlan) -> String = {
                if (expected == IsoExtractionSupport.WinPe) "An x64 UEFI WinPE FAT32 ISO is required."
                else "A Windows installer ISO is required."
            },
        ): WindowsMediaIso {
            require(expected != IsoExtractionSupport.Unsupported)
            val files = IsoImageReader.listFiles(source, forWinPe = expected == IsoExtractionSupport.WinPe)
            val plan = IsoImageReader.plan(files, imageName)
            if (plan.support != expected) {
                throw UnsupportedOperationException(unsupportedMessage(plan))
            }
            if (expected == IsoExtractionSupport.WinPe) {
                files.forEach { validateFat32IsoPath(it.path) }
            }
            return WindowsMediaIso(files, plan)
        }
    }
}
