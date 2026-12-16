package com.airmesh.core.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.common.FileMetadataValidator
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferError
import com.airmesh.core.model.TransferProgress
import com.airmesh.core.model.TransferResult
import com.airmesh.core.model.TransferState
import com.airmesh.core.network.PeerConnection
import com.airmesh.core.network.ProtocolFileMetadata
import com.airmesh.core.network.ProtocolMessage
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Chunked streaming file transfer over one framed-protocol session.
 *
 * Negotiation is consent-first: the sender offers validated metadata and
 * sends no payload byte until the receiver explicitly accepts. Files then
 * move sequentially in bounded chunks with real progress; the receiver
 * writes to temporary storage, verifies size and SHA-256 per file, and only
 * then publishes. Completion is mutual: the sender finishes with
 * TRANSFER_COMPLETE, the receiver acknowledges with its own TRANSFER_COMPLETE
 * after verification, and only then does the sender report COMPLETED. A
 * verification failure is reported back as TRANSFER_ERROR so neither side
 * claims success it did not observe.
 *
 * Incoming transfer messages arrive on [ReceiveChannel] inbox, routed by the
 * session layer (keepalive stays there); outgoing frames go through the
 * connection's thread-safe send. Cancelling the calling coroutine cancels
 * the transfer and notifies the peer best-effort.
 *
 * This engine moves payload only when its caller allows it: the production
 * coordinator refuses to run it over an unauthenticated session until
 * pairing/TLS lands.
 */
class FileTransferEngine(
    private val dispatchers: DispatcherProvider = DispatcherProvider(),
    private val config: TransferConfig = TransferConfig(),
    private val nanoTime: () -> Long = System::nanoTime,
) {

    interface Listener {
        fun onState(transferId: UUID, state: TransferState) {}
        fun onProgress(transferId: UUID, progress: TransferProgress, currentFile: FileMetadata?) {}
        fun onAccepted(transferId: UUID, acceptedFiles: List<FileMetadata>) {}
        fun onFileCompleted(
            transferId: UUID,
            file: FileMetadata,
            savedUri: String?,
            integrity: IntegrityStatus,
        ) {}
    }

    private object NoopListener : Listener

    /**
     * Validates an incoming offer before it is shown to the user or accepted.
     * Returns a rejection reason, or null when the offer may proceed.
     */
    fun validateOffer(
        offer: ProtocolMessage.TransferOffer,
        store: IncomingFileStore,
    ): String? {
        for (file in offer.files) {
            val domain = file.toDomain()
            when (val result = FileMetadataValidator.validate(domain)) {
                is FileMetadataValidator.Result.Invalid ->
                    return "Invalid file metadata for “${file.fileName}”: ${result.reason}."
                FileMetadataValidator.Result.Valid -> Unit
            }
            if (file.fileSize > config.maxFileSizeBytes) {
                return "“${file.fileName}” exceeds the maximum supported file size."
            }
            if (file.sha256 == null) {
                return "“${file.fileName}” has no SHA-256 digest to verify against."
            }
            if (FileMetadataValidator.sanitizeFileName(file.fileName) == null) {
                return "“${file.fileName}” has an unusable name."
            }
        }
        val available = store.availableBytes()
        if (offer.totalBytes > available - STORAGE_MARGIN_BYTES) {
            return "Not enough free storage for ${offer.totalBytes} bytes."
        }
        return null
    }

    suspend fun send(
        connection: PeerConnection,
        inbox: ReceiveChannel<ProtocolMessage>,
        transferId: UUID,
        files: List<PreparedOutgoingFile>,
        listener: Listener = NoopListener,
    ): TransferResult {
        require(files.isNotEmpty()) { "Nothing to send" }
        var state = TransferState.CREATED
        // Set by the inbox watcher when the peer cancels or errors mid-stream.
        val peerTerminalSignal = java.util.concurrent.atomic.AtomicReference<ProtocolMessage?>()
        fun moveTo(next: TransferState) {
            state = TransferStateMachine.transition(state, next)
            listener.onState(transferId, state)
        }
        return try {
            moveTo(TransferState.WAITING_FOR_ACCEPTANCE)
            connection.send(
                ProtocolMessage.TransferOffer(
                    sessionId = connection.sessionId,
                    transferId = transferId,
                    files = files.map { ProtocolFileMetadata.fromDomain(it.metadata) },
                    totalBytes = files.sumOf { it.metadata.fileSize },
                )
            )
            val reply = awaitOfferReply(inbox, transferId)
            when (reply) {
                is ProtocolMessage.TransferReject -> {
                    moveTo(TransferState.REJECTED)
                    return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.Unknown(reply.reason.ifBlank { "The peer declined the transfer." }))
                }
                is ProtocolMessage.TransferCancel -> {
                    moveTo(TransferState.CANCELLED)
                    return result(transferId, state, IntegrityStatus.NOT_VERIFIED, TransferError.Cancelled())
                }
                is ProtocolMessage.TransferErrorMessage -> {
                    moveTo(TransferState.FAILED)
                    return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.ProtocolError(reply.message))
                }
                is ProtocolMessage.TransferAccept -> Unit
                else -> {
                    moveTo(TransferState.FAILED)
                    return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.ProtocolError("Unexpected ${reply.type.name} during negotiation."))
                }
            }
            val acceptedIds = (reply as ProtocolMessage.TransferAccept).acceptedFileIds.toSet()
            val accepted = files.filter { it.metadata.fileId in acceptedIds.map { id -> id.toString() } }
            if (accepted.isEmpty()) {
                moveTo(TransferState.REJECTED)
                return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                    TransferError.Unknown("The peer accepted no files."))
            }
            moveTo(TransferState.ACCEPTED)
            listener.onAccepted(transferId, accepted.map { it.metadata })

            coroutineScope {
                // Watch for peer cancel/error/acknowledgement while streaming;
                // the sender is otherwise not reading during chunk sends.
                val peerSignal = CompletableDeferred<ProtocolMessage>()
                val watcher = launch {
                    try {
                        for (message in inbox) {
                            if (message.transferId != transferId) continue
                            when (message) {
                                is ProtocolMessage.TransferCancel,
                                is ProtocolMessage.TransferErrorMessage -> {
                                    peerTerminalSignal.set(message)
                                    peerSignal.complete(message)
                                    // The peer has stopped reading payload;
                                    // in-flight frames cannot be resynchronised
                                    // and a blocked chunk write would otherwise
                                    // wedge forever. Closing the connection is
                                    // what unblocks it; the session ends and
                                    // the user reconnects for another transfer.
                                    connection.close()
                                    break
                                }
                                is ProtocolMessage.TransferComplete -> {
                                    peerSignal.complete(message)
                                    break
                                }
                                else -> Unit
                            }
                        }
                        if (!peerSignal.isCompleted) {
                            peerSignal.completeExceptionally(
                                IOException("The connection closed during the transfer.")
                            )
                        }
                    } catch (e: CancellationException) {
                        // Streaming finished first; nothing to signal.
                    }
                }
                try {
                    moveTo(TransferState.PREPARING)
                    val totalBytes = accepted.sumOf { it.metadata.fileSize }
                    val tracker = ProgressTracker(totalBytes, nanoTime)
                    val throttler = ProgressThrottler(nanoTime = nanoTime)
                    var sentBytes = 0L
                    moveTo(TransferState.TRANSFERRING)
                    for (file in accepted) {
                        if (peerSignal.isCompleted) break
                        connection.send(
                            ProtocolMessage.FileMetadataMessage(
                                sessionId = connection.sessionId,
                                transferId = transferId,
                                metadata = ProtocolFileMetadata.fromDomain(file.metadata),
                            )
                        )
                        sentBytes = streamFile(
                            connection, transferId, file, sentBytes, tracker, throttler, listener,
                        ) { peerSignal.isCompleted }
                        if (peerSignal.isCompleted) break
                        connection.send(
                            ProtocolMessage.FileComplete(
                                sessionId = connection.sessionId,
                                transferId = transferId,
                                fileId = UUID.fromString(file.metadata.fileId),
                                sha256 = file.metadata.sha256
                                    ?: throw IllegalStateException("Prepared file has no digest"),
                            )
                        )
                        listener.onFileCompleted(
                            transferId, file.metadata, null, IntegrityStatus.NOT_VERIFIED,
                        )
                    }
                    if (!peerSignal.isCompleted) {
                        connection.send(
                            ProtocolMessage.TransferComplete(
                                sessionId = connection.sessionId,
                                transferId = transferId,
                                fileCount = accepted.size,
                                totalBytes = totalBytes,
                            )
                        )
                        moveTo(TransferState.VERIFYING)
                        listener.onProgress(transferId, tracker.record(sentBytes), null)
                    }
                    val signal = withTimeout(config.idleTimeoutMillis) { peerSignal.await() }
                    when (signal) {
                        is ProtocolMessage.TransferComplete -> {
                            val countsMatch = signal.fileCount == accepted.size &&
                                signal.totalBytes == totalBytes
                            if (countsMatch) {
                                moveTo(TransferState.COMPLETED)
                                result(transferId, state, IntegrityStatus.VERIFIED)
                            } else {
                                moveTo(TransferState.FAILED)
                                result(transferId, state, IntegrityStatus.FAILED,
                                    TransferError.ProtocolError(
                                        "The peer confirmed different totals than were sent."))
                            }
                        }
                        is ProtocolMessage.TransferCancel -> {
                            moveTo(TransferState.CANCELLED)
                            result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                                TransferError.Cancelled())
                        }
                        is ProtocolMessage.TransferErrorMessage -> {
                            val integrity = if (signal.code == CODE_INTEGRITY_FAILED) {
                                IntegrityStatus.FAILED
                            } else {
                                IntegrityStatus.NOT_VERIFIED
                            }
                            moveTo(TransferState.FAILED)
                            result(transferId, state, integrity,
                                TransferError.ProtocolError(signal.message))
                        }
                        else -> {
                            moveTo(TransferState.FAILED)
                            result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                                TransferError.ProtocolError("Unexpected ${signal.type.name}."))
                        }
                    }
                } finally {
                    watcher.cancel()
                }
            }
        } catch (e: TimeoutCancellationException) {
            moveTo(TransferState.FAILED)
            result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                TransferError.ConnectionFailed("The peer stopped responding."))
        } catch (e: CancellationException) {
            moveTo(TransferState.CANCELLED)
            notifyCancel(connection, transferId)
            throw e
        } catch (e: Exception) {
            // A send aborted by the watcher's connection close surfaces here;
            // the peer's own cancel/error is the honest outcome, not a
            // generic failure.
            when (val signal = peerTerminalSignal.get()) {
                is ProtocolMessage.TransferCancel -> {
                    moveTo(TransferState.CANCELLED)
                    result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.Cancelled())
                }
                is ProtocolMessage.TransferErrorMessage -> {
                    moveTo(TransferState.FAILED)
                    result(
                        transferId, state,
                        if (signal.code == CODE_INTEGRITY_FAILED) {
                            IntegrityStatus.FAILED
                        } else {
                            IntegrityStatus.NOT_VERIFIED
                        },
                        TransferError.ProtocolError(signal.message),
                    )
                }
                else -> {
                    moveTo(TransferState.FAILED)
                    result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.Unknown(e.message ?: "Transfer failed."))
                }
            }
        }
    }

    /**
     * Receives an offer the user has accepted. Sends TRANSFER_ACCEPT, then
     * streams each file to temporary storage, verifies, and publishes.
     * Callers must run [validateOffer] first; it is re-checked here.
     */
    suspend fun receive(
        connection: PeerConnection,
        inbox: ReceiveChannel<ProtocolMessage>,
        offer: ProtocolMessage.TransferOffer,
        store: IncomingFileStore,
        listener: Listener = NoopListener,
    ): TransferResult {
        val transferId = offer.transferId
        var state = TransferState.WAITING_FOR_ACCEPTANCE
        fun moveTo(next: TransferState) {
            state = TransferStateMachine.transition(state, next)
            listener.onState(transferId, state)
        }
        listener.onState(transferId, state)

        validateOffer(offer, store)?.let { reason ->
            runCatching {
                connection.send(
                    ProtocolMessage.TransferReject(connection.sessionId, transferId, reason)
                )
            }
            moveTo(TransferState.REJECTED)
            return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                TransferError.StorageError(reason))
        }

        val tracker = ProgressTracker(offer.totalBytes, nanoTime)
        val throttler = ProgressThrottler(nanoTime = nanoTime)
        var receivedBytes = 0L
        var currentFile: FileMetadata? = null
        try {
            connection.send(
                ProtocolMessage.TransferAccept(
                    sessionId = connection.sessionId,
                    transferId = transferId,
                    acceptedFileIds = offer.files.map { it.fileId },
                )
            )
            moveTo(TransferState.ACCEPTED)
            moveTo(TransferState.PREPARING)

            for (offered in offer.files) {
                val metadata = offered.toDomain()
                currentFile = metadata
                val metadataMessage = awaitMessage(inbox, transferId)
                when (metadataMessage) {
                    is ProtocolMessage.TransferCancel -> {
                        store.discardTransfer(transferId.toString())
                        moveTo(TransferState.CANCELLED)
                        return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                            TransferError.Cancelled())
                    }
                    is ProtocolMessage.TransferErrorMessage -> {
                        store.discardTransfer(transferId.toString())
                        moveTo(TransferState.FAILED)
                        return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                            TransferError.ProtocolError(metadataMessage.message))
                    }
                    is ProtocolMessage.FileMetadataMessage -> {
                        if (!metadataMatches(offered, metadataMessage.metadata)) {
                            return failReceive(
                                connection, store, transferId, metadata,
                                "File metadata did not match the accepted offer.",
                            ) { moveTo(it) }
                        }
                    }
                    else -> return failReceive(
                        connection, store, transferId, metadata,
                        "Expected FILE_METADATA, received ${metadataMessage.type.name}.",
                    ) { moveTo(it) }
                }

                moveTo(TransferState.TRANSFERRING)
                val outcome = receiveFile(
                    connection, inbox, transferId, metadata, store,
                    tracker, throttler, receivedBytes, listener,
                )
                when (outcome) {
                    is ReceiveFileOutcome.Completed -> {
                        receivedBytes += metadata.fileSize
                        listener.onFileCompleted(
                            transferId, metadata, outcome.savedUri, IntegrityStatus.VERIFIED,
                        )
                        currentFile = null
                    }
                    is ReceiveFileOutcome.Cancelled -> {
                        moveTo(TransferState.CANCELLED)
                        return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                            TransferError.Cancelled())
                    }
                    is ReceiveFileOutcome.Failed -> {
                        moveTo(TransferState.FAILED)
                        return result(transferId, state, outcome.integrity, outcome.error)
                    }
                }
            }

            val completion = awaitMessage(inbox, transferId)
            when (completion) {
                is ProtocolMessage.TransferComplete -> {
                    if (completion.fileCount != offer.files.size ||
                        completion.totalBytes != offer.totalBytes
                    ) {
                        return failReceive(
                            connection, store, transferId, null,
                            "Completion totals did not match the accepted offer.",
                        ) { moveTo(it) }
                    }
                }
                is ProtocolMessage.TransferCancel -> {
                    moveTo(TransferState.CANCELLED)
                    return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.Cancelled())
                }
                is ProtocolMessage.TransferErrorMessage -> {
                    moveTo(TransferState.FAILED)
                    return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                        TransferError.ProtocolError(completion.message))
                }
                else -> return failReceive(
                    connection, store, transferId, null,
                    "Expected TRANSFER_COMPLETE, received ${completion.type.name}.",
                ) { moveTo(it) }
            }

            moveTo(TransferState.VERIFYING)
            listener.onProgress(transferId, tracker.record(receivedBytes), null)
            // Acknowledge only after every file verified and published.
            connection.send(
                ProtocolMessage.TransferComplete(
                    sessionId = connection.sessionId,
                    transferId = transferId,
                    fileCount = offer.files.size,
                    totalBytes = offer.totalBytes,
                )
            )
            moveTo(TransferState.COMPLETED)
            return result(transferId, state, IntegrityStatus.VERIFIED)
        } catch (e: TimeoutCancellationException) {
            store.discardTransfer(transferId.toString())
            moveTo(TransferState.FAILED)
            return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                TransferError.ConnectionFailed("The peer stopped responding."))
        } catch (e: CancellationException) {
            currentFile?.let { store.discardFile(transferId.toString(), it) }
            store.discardTransfer(transferId.toString())
            moveTo(TransferState.CANCELLED)
            notifyCancel(connection, transferId)
            throw e
        } catch (e: Exception) {
            store.discardTransfer(transferId.toString())
            moveTo(TransferState.FAILED)
            return result(transferId, state, IntegrityStatus.NOT_VERIFIED,
                TransferError.Unknown(e.message ?: "Transfer failed."))
        }
    }

    private sealed interface ReceiveFileOutcome {
        data class Completed(val savedUri: String) : ReceiveFileOutcome
        data object Cancelled : ReceiveFileOutcome
        data class Failed(val error: TransferError, val integrity: IntegrityStatus) :
            ReceiveFileOutcome
    }

    private suspend fun receiveFile(
        connection: PeerConnection,
        inbox: ReceiveChannel<ProtocolMessage>,
        transferId: UUID,
        metadata: FileMetadata,
        store: IncomingFileStore,
        tracker: ProgressTracker,
        throttler: ProgressThrottler,
        bytesBeforeFile: Long,
        listener: Listener,
    ): ReceiveFileOutcome {
        val expectedSha = metadata.sha256
            ?: return ReceiveFileOutcome.Failed(
                TransferError.IntegrityFailed("No digest was offered for ${metadata.fileName}."),
                IntegrityStatus.FAILED,
            )
        val digest = Sha256.newDigest()
        var fileBytes = 0L
        val sink = try {
            withContext(dispatchers.io) { store.beginFile(transferId.toString(), metadata) }
        } catch (e: IOException) {
            return ReceiveFileOutcome.Failed(
                TransferError.StorageError("Could not create storage for ${metadata.fileName}."),
                IntegrityStatus.NOT_VERIFIED,
            )
        }
        try {
            while (true) {
                val message = awaitMessage(inbox, transferId)
                when (message) {
                    is ProtocolMessage.FileChunk -> {
                        if (message.fileId.toString() != metadata.fileId) {
                            return failFile(connection, store, transferId, metadata, sink,
                                "Chunk arrived for an unexpected file.")
                        }
                        if (message.offset != fileBytes) {
                            return failFile(connection, store, transferId, metadata, sink,
                                "Chunk offset ${message.offset} did not match expected $fileBytes.")
                        }
                        if (message.data.size > metadata.chunkSize) {
                            return failFile(connection, store, transferId, metadata, sink,
                                "Chunk exceeded the negotiated chunk size.")
                        }
                        if (fileBytes + message.data.size > metadata.fileSize) {
                            return failFile(connection, store, transferId, metadata, sink,
                                "Peer sent more bytes than the offered file size.")
                        }
                        withContext(dispatchers.io) { sink.write(message.data) }
                        digest.update(message.data)
                        fileBytes += message.data.size
                        val total = bytesBeforeFile + fileBytes
                        if (throttler.shouldEmit(total)) {
                            listener.onProgress(transferId, tracker.record(total), metadata)
                        }
                    }
                    is ProtocolMessage.FileComplete -> {
                        if (message.fileId.toString() != metadata.fileId) {
                            return failFile(connection, store, transferId, metadata, sink,
                                "Completion arrived for an unexpected file.")
                        }
                        withContext(dispatchers.io) { sink.flush() }
                        listener.onState(transferId, TransferState.VERIFYING)
                        val actualSha = Sha256.hex(digest.digest())
                        val sizeOk = fileBytes == metadata.fileSize
                        val digestOk = Sha256.matches(expectedSha, actualSha) &&
                            Sha256.matches(message.sha256, actualSha)
                        if (!sizeOk || !digestOk) {
                            runCatching { sink.close() }
                            store.discardFile(transferId.toString(), metadata)
                            sendError(
                                connection, transferId, CODE_INTEGRITY_FAILED,
                                "SHA-256 verification failed for ${metadata.fileName}.",
                            )
                            return ReceiveFileOutcome.Failed(
                                TransferError.IntegrityFailed(
                                    "SHA-256 verification failed for ${metadata.fileName}; " +
                                        "the file was not saved."
                                ),
                                IntegrityStatus.FAILED,
                            )
                        }
                        runCatching { sink.close() }
                        val savedUri = try {
                            withContext(dispatchers.io) {
                                store.completeFile(transferId.toString(), metadata)
                            }
                        } catch (e: IOException) {
                            store.discardFile(transferId.toString(), metadata)
                            sendError(connection, transferId, CODE_STORAGE_FAILED,
                                "Could not save ${metadata.fileName}.")
                            return ReceiveFileOutcome.Failed(
                                TransferError.StorageError(
                                    "Could not save ${metadata.fileName}: ${e.message}"),
                                IntegrityStatus.VERIFIED,
                            )
                        }
                        listener.onProgress(
                            transferId,
                            tracker.record(bytesBeforeFile + fileBytes),
                            metadata,
                        )
                        return ReceiveFileOutcome.Completed(savedUri)
                    }
                    is ProtocolMessage.TransferCancel -> {
                        runCatching { sink.close() }
                        store.discardTransfer(transferId.toString())
                        return ReceiveFileOutcome.Cancelled
                    }
                    is ProtocolMessage.TransferErrorMessage -> {
                        runCatching { sink.close() }
                        store.discardTransfer(transferId.toString())
                        return ReceiveFileOutcome.Failed(
                            TransferError.ProtocolError(message.message),
                            IntegrityStatus.NOT_VERIFIED,
                        )
                    }
                    else -> return failFile(
                        connection, store, transferId, metadata, sink,
                        "Unexpected ${message.type.name} while receiving ${metadata.fileName}.",
                    )
                }
            }
        } catch (e: TimeoutCancellationException) {
            runCatching { sink.close() }
            throw e
        } catch (e: CancellationException) {
            runCatching { sink.close() }
            throw e
        } catch (e: IOException) {
            runCatching { sink.close() }
            store.discardFile(transferId.toString(), metadata)
            sendError(connection, transferId, CODE_STORAGE_FAILED,
                "Storage failed while receiving ${metadata.fileName}.")
            return ReceiveFileOutcome.Failed(
                TransferError.StorageError("Storage failed: ${e.message}"),
                IntegrityStatus.NOT_VERIFIED,
            )
        }
    }

    private suspend fun streamFile(
        connection: PeerConnection,
        transferId: UUID,
        file: PreparedOutgoingFile,
        bytesBeforeFile: Long,
        tracker: ProgressTracker,
        throttler: ProgressThrottler,
        listener: Listener,
        peerSignalled: () -> Boolean,
    ): Long {
        val metadata = file.metadata
        val chunkSize = metadata.chunkSize
        var offset = 0L
        withContext(dispatchers.io) { file.openStream() }.use { input ->
            val buffer = ByteArray(chunkSize)
            while (offset < metadata.fileSize) {
                currentCoroutineContext().ensureActive()
                if (peerSignalled()) break
                val wanted = minOf(chunkSize.toLong(), metadata.fileSize - offset).toInt()
                val read = withContext(dispatchers.io) { readFully(input, buffer, wanted) }
                if (read <= 0) {
                    throw IOException(
                        "“${metadata.fileName}” ended after $offset of ${metadata.fileSize} bytes."
                    )
                }
                connection.send(
                    ProtocolMessage.FileChunk(
                        sessionId = connection.sessionId,
                        transferId = transferId,
                        fileId = UUID.fromString(metadata.fileId),
                        offset = offset,
                        data = buffer.copyOf(read),
                    )
                )
                offset += read
                val total = bytesBeforeFile + offset
                if (throttler.shouldEmit(total)) {
                    listener.onProgress(transferId, tracker.record(total), metadata)
                }
            }
            // The source must not have grown since preparation either. Only
            // checked on natural completion — a peer-cancel break leaves the
            // stream legitimately unread.
            if (offset == metadata.fileSize) {
                val extra = withContext(dispatchers.io) { input.read() }
                if (extra >= 0) {
                    throw IOException("“${metadata.fileName}” grew while it was being sent.")
                }
            }
        }
        listener.onProgress(transferId, tracker.record(bytesBeforeFile + offset), metadata)
        return bytesBeforeFile + offset
    }

    private fun readFully(input: java.io.InputStream, buffer: ByteArray, wanted: Int): Int {
        var total = 0
        while (total < wanted) {
            val read = input.read(buffer, total, wanted - total)
            if (read < 0) break
            if (read == 0) {
                val single = input.read()
                if (single < 0) break
                buffer[total] = single.toByte()
                total++
            } else {
                total += read
            }
        }
        return total
    }

    private suspend fun awaitOfferReply(
        inbox: ReceiveChannel<ProtocolMessage>,
        transferId: UUID,
    ): ProtocolMessage = withTimeout(config.offerTimeoutMillis) {
        while (true) {
            val message = inbox.receive()
            if (message.transferId == transferId) return@withTimeout message
            // Messages for other transfers are the router's concern; ignore.
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private suspend fun awaitMessage(
        inbox: ReceiveChannel<ProtocolMessage>,
        transferId: UUID,
    ): ProtocolMessage = withTimeout(config.idleTimeoutMillis) {
        while (true) {
            val message = inbox.receive()
            if (message.transferId == transferId) return@withTimeout message
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    private fun metadataMatches(
        offered: ProtocolFileMetadata,
        received: ProtocolFileMetadata,
    ): Boolean =
        offered.fileId == received.fileId &&
            offered.fileSize == received.fileSize &&
            offered.chunkSize == received.chunkSize &&
            offered.sha256.equals(received.sha256, ignoreCase = true)

    private suspend fun failFile(
        connection: PeerConnection,
        store: IncomingFileStore,
        transferId: UUID,
        metadata: FileMetadata,
        sink: java.io.OutputStream,
        reason: String,
    ): ReceiveFileOutcome {
        runCatching { sink.close() }
        store.discardTransfer(transferId.toString())
        sendError(connection, transferId, CODE_PROTOCOL_VIOLATION, reason)
        return ReceiveFileOutcome.Failed(
            TransferError.ProtocolError(reason),
            IntegrityStatus.NOT_VERIFIED,
        )
    }

    private suspend fun failReceive(
        connection: PeerConnection,
        store: IncomingFileStore,
        transferId: UUID,
        metadata: FileMetadata?,
        reason: String,
        moveTo: (TransferState) -> Unit,
    ): TransferResult {
        store.discardTransfer(transferId.toString())
        sendError(connection, transferId, CODE_PROTOCOL_VIOLATION, reason)
        moveTo(TransferState.FAILED)
        return result(transferId, TransferState.FAILED, IntegrityStatus.NOT_VERIFIED,
            TransferError.ProtocolError(reason))
    }

    private suspend fun sendError(
        connection: PeerConnection,
        transferId: UUID,
        code: String,
        message: String,
    ) {
        runCatching {
            connection.send(
                ProtocolMessage.TransferErrorMessage(
                    sessionId = connection.sessionId,
                    transferId = transferId,
                    code = code,
                    message = message,
                )
            )
        }
    }

    private suspend fun notifyCancel(connection: PeerConnection, transferId: UUID) {
        withContext(NonCancellable) {
            runCatching {
                withTimeout(CANCEL_NOTIFY_TIMEOUT_MILLIS) {
                    connection.send(
                        ProtocolMessage.TransferCancel(
                            sessionId = connection.sessionId,
                            transferId = transferId,
                            reason = "Cancelled by the user.",
                        )
                    )
                }
            }
        }
    }

    private fun result(
        transferId: UUID,
        state: TransferState,
        integrity: IntegrityStatus,
        error: TransferError? = null,
    ): TransferResult = TransferResult(transferId.toString(), state, integrity, error)

    companion object {
        const val CODE_INTEGRITY_FAILED = "integrity_failed"
        const val CODE_STORAGE_FAILED = "storage_failed"
        const val CODE_PROTOCOL_VIOLATION = "protocol_violation"
        private const val STORAGE_MARGIN_BYTES = 8L * 1024 * 1024
        private const val CANCEL_NOTIFY_TIMEOUT_MILLIS = 3_000L
    }
}
