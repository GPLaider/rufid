package io.github.rufid.core

object IsoImageReader {
    fun listFiles(source: SeekableByteSource): List<ExtractableIsoFile> {
        UdfReader(source).listFiles()?.let { return it }
        val reader = Iso9660Reader(source)
        return reader.listFiles().map { file ->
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
        plan(listFiles(source), imageName)

    internal fun plan(files: List<ExtractableIsoFile>, imageName: String): IsoExtractionPlan =
        IsoExtractionPlanner.plan(imageName, files.map { IsoFileEntry(it.path, it.size) })
}

/** The file readers borrow the original source, which must stay open through the write. */
internal class WindowsInstallerIso private constructor(
    val files: List<ExtractableIsoFile>,
    val plan: IsoExtractionPlan,
) {
    companion object {
        fun read(
            source: SeekableByteSource,
            imageName: String,
            unsupportedMessage: (IsoExtractionPlan) -> String = { "A Windows installer ISO is required." },
        ): WindowsInstallerIso {
            val files = IsoImageReader.listFiles(source)
            val plan = IsoImageReader.plan(files, imageName)
            if (plan.support != IsoExtractionSupport.WindowsInstaller) {
                throw UnsupportedOperationException(unsupportedMessage(plan))
            }
            return WindowsInstallerIso(files, plan)
        }
    }
}
