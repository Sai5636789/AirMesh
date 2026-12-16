package com.airmesh.data.transfer

import android.content.Context
import android.net.Uri
import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.transfer.OutgoingPreparer
import com.airmesh.core.transfer.PreparedOutgoingFile
import com.airmesh.core.transfer.StreamOutgoingPreparer
import com.airmesh.core.transfer.TransferConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SAF-backed outgoing preparation: source bytes come from ContentResolver
 * streams (never assumed filesystem paths); unknown-size documents are
 * staged in cache while their size and SHA-256 are computed.
 */
@Singleton
class SafOutgoingPreparer @Inject constructor(
    @ApplicationContext context: Context,
    dispatchers: DispatcherProvider,
) : OutgoingPreparer {

    private val delegate = StreamOutgoingPreparer(
        stagingDir = File(context.cacheDir, "airmesh-outgoing"),
        config = TransferConfig(),
        dispatchers = dispatchers,
        openSource = { file ->
            file.sourceUri?.let { uri ->
                runCatching { context.contentResolver.openInputStream(Uri.parse(uri)) }
                    .getOrNull()
            }
        },
    )

    override suspend fun prepare(files: List<FileMetadata>): List<PreparedOutgoingFile> =
        delegate.prepare(files)

    override fun cleanup(prepared: List<PreparedOutgoingFile>) =
        delegate.cleanup(prepared)
}
