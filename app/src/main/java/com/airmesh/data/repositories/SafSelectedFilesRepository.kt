package com.airmesh.data.repositories

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.domain.repositories.SelectedFilesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads real metadata for SAF-picked documents via ContentResolver. Content
 * URIs are never converted to assumed filesystem paths.
 */
@Singleton
class SafSelectedFilesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) : SelectedFilesRepository {

    override suspend fun describe(uris: List<String>): List<FileMetadata> =
        withContext(dispatchers.io) {
            uris.mapNotNull { raw -> describeOne(Uri.parse(raw)) }
        }

    private fun describeOne(uri: Uri): FileMetadata? {
        val resolver = context.contentResolver
        var name: String? = null
        var size: Long = -1L
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
            }
        }
        val displayName = name ?: uri.lastPathSegment ?: return null
        return FileMetadata(
            fileId = UUID.randomUUID().toString(),
            fileName = displayName,
            mimeType = resolver.getType(uri) ?: "application/octet-stream",
            fileSize = size,
            sourceUri = uri.toString(),
        )
    }
}
