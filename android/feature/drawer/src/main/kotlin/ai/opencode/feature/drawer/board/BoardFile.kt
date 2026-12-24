package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.files.AttachmentFileType
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.feature.media.AgentFileShareClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.model.BoardAttachment
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** A file chosen on the phone for a task, read whole. */
class BoardFile(val name: String, val mime: String, val data: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is BoardFile && other.name == name && other.mime == mime && other.data.contentEquals(data)

    override fun hashCode(): Int = 31 * name.hashCode() + data.contentHashCode()
    override fun toString(): String = "BoardFile(${data.size} bytes)"

    companion object {
        /** What the phone reads into memory for one upload. */
        const val MAXIMUM_BYTES = 100L * 1024 * 1024

        /** The file at [uri], or null when it can't be read or is over [MAXIMUM_BYTES]. */
        suspend fun read(resolver: ContentResolver, uri: Uri): BoardFile? = withContext(Dispatchers.IO) {
            try {
                var name: String? = null
                var size = 0L
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        name = cursor.getString(0)
                        size = if (cursor.isNull(1)) 0 else cursor.getLong(1)
                    }
                }
                // A quarter of the heap: the request body holds the bytes again while it's sent.
                val limit = minOf(MAXIMUM_BYTES, Runtime.getRuntime().maxMemory() / 4)
                if (size > limit) return@withContext null
                val data = resolver.openInputStream(uri)?.use { it.readNBytesUpTo(limit) } ?: return@withContext null
                val fileName = AttachmentFileType.sanitizedName(name ?: uri.lastPathSegment ?: "file")
                BoardFile(fileName, AttachmentFileType.mime(fileName, resolver.getType(uri), data.copyOf(minOf(data.size, 4096))), data)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

        private fun java.io.InputStream.readNBytesUpTo(limit: Long): ByteArray? {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = read(buffer)
                if (read < 0) return output.toByteArray()
                if (output.size() + read > limit) return null
                output.write(buffer, 0, read)
            }
        }
    }
}

/** Opens a task's file in another app, from a copy in the file viewer's shared cache folder. */
class BoardFilesClient(val open: suspend (data: ByteArray, attachment: BoardAttachment) -> Unit) {
    companion object Key : DependencyKey<BoardFilesClient> {
        override val liveValue: BoardFilesClient = BoardFilesClient { data, attachment ->
            val folder = File(dependency(AppContext).cacheDir, "AgentFiles/board/${AttachmentFileType.sanitizedName(attachment.id)}")
            val file = File(folder, AttachmentFileType.sanitizedName(attachment.name))
            withContext(Dispatchers.IO) {
                try {
                    folder.mkdirs()
                    file.writeBytes(data)
                } catch (_: IOException) {
                    throw OpenCodeClientError(localized(R.string.drawer_board_file_save_failed))
                }
            }
            if (!dependency(AgentFileShareClient).view(file, attachment.mime)) {
                throw OpenCodeClientError(localized(R.string.drawer_board_file_no_app))
            }
        }

        override val testValue: BoardFilesClient get() = BoardFilesClient { _, _ -> }
    }
}
