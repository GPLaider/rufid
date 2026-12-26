package io.github.rufid.storage

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import io.github.rufid.core.SeekableByteSource
import java.io.Closeable
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer

data class AndroidUriImageSource(
    val uri: Uri,
    val name: String,
    val size: Long,
) {
    fun open(contentResolver: ContentResolver): InputStream =
        requireNotNull(contentResolver.openInputStream(uri)) { "Unable to open $uri" }

    /** Only system-local whole files may supply random-read hints for Direct. */
    fun permitsLocalScan(file: FileInputStream): Boolean {
        if (size < 25165824L || uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        if (uri.authority != "com.android.externalstorage.documents" &&
            uri.authority != "com.android.providers.downloads.documents" &&
            uri.authority != "com.android.providers.media.documents"
        ) return false
        return try {
            val stat = android.system.Os.fstat(file.fd)
            android.system.OsConstants.S_ISREG(stat.st_mode) && stat.st_size == size &&
                file.channel.size() == size && file.channel.position() == 0L
        } catch (_: android.system.ErrnoException) {
            false
        } catch (_: java.io.IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }
    }

    fun openSeekable(contentResolver: ContentResolver): AndroidSeekableByteSource =
        AndroidSeekableByteSource(
            requireNotNull(contentResolver.openFileDescriptor(uri, "r")) { "Unable to open $uri" },
            size,
        )

    companion object {
        fun from(contentResolver: ContentResolver, uri: Uri): AndroidUriImageSource {
            var name = uri.lastPathSegment ?: "selected-image"
            var size = -1L

            val cursor = contentResolver.query(uri, null, null, null, null)
                ?: return AndroidUriImageSource(uri, name, size)
            cursor.use {
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameColumn >= 0) name = cursor.getString(nameColumn)
                    if (sizeColumn >= 0) size = cursor.getLong(sizeColumn)
                }
            }

            return AndroidUriImageSource(uri, name, size)
        }
    }
}

class AndroidSeekableByteSource(
    private val descriptor: ParcelFileDescriptor,
    override val sizeBytes: Long,
) : SeekableByteSource, Closeable {
    private val input = FileInputStream(descriptor.fileDescriptor)
    private val channel = input.channel

    override fun readAt(byteOffset: Long, buffer: ByteArray, offset: Int, length: Int): Int =
        channel.read(ByteBuffer.wrap(buffer, offset, length), byteOffset)

    override fun close() {
        input.close()
        descriptor.close()
    }
}
