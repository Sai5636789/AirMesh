package com.airmesh.data.repositories

import com.airmesh.core.database.TransferFileDao
import com.airmesh.core.database.TransferFileEntity
import com.airmesh.core.database.TransferSessionDao
import com.airmesh.core.database.TransferSessionEntity
import com.airmesh.core.database.TrustedDeviceDao
import com.airmesh.core.database.TrustedDeviceEntity
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.model.TrustedDevice
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.TrustedDeviceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private fun TransferSessionEntity.toDomain(files: List<FileMetadata>): TransferSession =
    TransferSession(
        transferId = transferId,
        direction = direction,
        peerName = peerName,
        peerFingerprint = peerFingerprint,
        state = state,
        files = files,
        bytesTransferred = bytesTransferred,
        totalBytes = totalBytes,
        startedAtEpochMillis = startedAtEpochMillis,
        completedAtEpochMillis = completedAtEpochMillis,
        integrityStatus = integrityStatus,
        errorMessage = errorMessage,
    )

private fun TransferFileEntity.toDomain(): FileMetadata = FileMetadata(
    fileId = fileId,
    fileName = fileName,
    mimeType = mimeType,
    fileSize = fileSize,
    sha256 = sha256,
    chunkSize = chunkSize,
    sourceUri = sourceUri ?: savedUri,
)

@Singleton
class RoomTransferHistoryRepository @Inject constructor(
    private val sessionDao: TransferSessionDao,
    private val fileDao: TransferFileDao,
    private val attemptDao: com.airmesh.core.database.TransferAttemptDao,
) : TransferHistoryRepository {

    override fun observeHistory(): Flow<List<TransferSession>> =
        sessionDao.observeAll().map { sessions -> sessions.map { it.toDomain(emptyList()) } }

    override fun observeRecent(limit: Int): Flow<List<TransferSession>> =
        sessionDao.observeRecent(limit).map { sessions -> sessions.map { it.toDomain(emptyList()) } }

    override fun observeActive(): Flow<List<TransferSession>> =
        sessionDao.observeActive().map { sessions -> sessions.map { it.toDomain(emptyList()) } }

    override fun observeSession(transferId: String): Flow<TransferSession?> =
        combine(
            sessionDao.observeById(transferId),
            fileDao.observeForTransfer(transferId),
        ) { session, files -> session?.toDomain(files.map { it.toDomain() }) }

    override suspend fun recordSession(session: TransferSession) {
        sessionDao.upsert(
            TransferSessionEntity(
                transferId = session.transferId,
                direction = session.direction,
                peerName = session.peerName,
                peerFingerprint = session.peerFingerprint,
                state = session.state,
                bytesTransferred = session.bytesTransferred,
                totalBytes = session.totalBytes,
                startedAtEpochMillis = session.startedAtEpochMillis,
                completedAtEpochMillis = session.completedAtEpochMillis,
                integrityStatus = session.integrityStatus,
                errorMessage = session.errorMessage,
            )
        )
        if (session.files.isNotEmpty()) {
            fileDao.upsertAll(session.files.map { file ->
                TransferFileEntity(
                    fileId = file.fileId,
                    transferId = session.transferId,
                    fileName = file.fileName,
                    mimeType = file.mimeType,
                    fileSize = file.fileSize,
                    sha256 = file.sha256,
                    chunkSize = file.chunkSize,
                    sourceUri = file.sourceUri,
                    savedUri = null,
                    bytesTransferred = 0L,
                    integrityStatus = IntegrityStatus.NOT_VERIFIED,
                )
            })
        }
    }

    override suspend fun updateState(
        transferId: String,
        state: TransferState,
        errorMessage: String?,
    ) {
        sessionDao.updateState(
            transferId = transferId,
            state = state,
            completedAt = if (state.isTerminal) System.currentTimeMillis() else null,
            error = errorMessage,
        )
    }

    override suspend fun clearHistory() = sessionDao.deleteAll()

    override suspend fun failStaleActiveSessions() {
        sessionDao.failNonTerminal(System.currentTimeMillis())
    }

    override suspend fun updateProgress(transferId: String, bytesTransferred: Long, totalBytes: Long) =
        sessionDao.updateProgress(transferId, bytesTransferred, totalBytes)

    override suspend fun updateIntegrity(transferId: String, integrity: IntegrityStatus) =
        sessionDao.updateIntegrity(transferId, integrity)

    override suspend fun updateFileResult(
        transferId: String,
        fileId: String,
        bytesTransferred: Long,
        integrity: IntegrityStatus,
        savedUri: String?,
    ) = fileDao.updateResult(transferId, fileId, bytesTransferred, integrity, savedUri)

    override suspend fun recordAttempt(
        transferId: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long?,
        resultState: TransferState?,
        errorMessage: String?,
    ) {
        attemptDao.insert(
            com.airmesh.core.database.TransferAttemptEntity(
                transferId = transferId,
                startedAtEpochMillis = startedAtEpochMillis,
                endedAtEpochMillis = endedAtEpochMillis,
                resultState = resultState,
                errorMessage = errorMessage,
            )
        )
    }
}

@Singleton
class RoomTrustedDeviceRepository @Inject constructor(
    private val dao: TrustedDeviceDao,
) : TrustedDeviceRepository {

    override fun observeTrustedDevices(): Flow<List<TrustedDevice>> =
        dao.observeAll().map { devices ->
            devices.map {
                TrustedDevice(
                    fingerprint = it.fingerprint,
                    displayName = it.displayName,
                    pairedAtEpochMillis = it.pairedAtEpochMillis,
                    lastConnectedAtEpochMillis = it.lastConnectedAtEpochMillis,
                )
            }
        }

    override suspend fun trustedDevices(): List<TrustedDevice> =
        dao.getAll().map {
            TrustedDevice(it.fingerprint, it.displayName, it.pairedAtEpochMillis, it.lastConnectedAtEpochMillis)
        }

    override suspend fun findByFingerprint(fingerprint: String): TrustedDevice? =
        dao.byFingerprint(fingerprint)?.let {
            TrustedDevice(it.fingerprint, it.displayName, it.pairedAtEpochMillis, it.lastConnectedAtEpochMillis)
        }

    override suspend fun trust(device: TrustedDevice) {
        dao.upsert(
            TrustedDeviceEntity(
                fingerprint = device.fingerprint,
                displayName = device.displayName,
                pairedAtEpochMillis = device.pairedAtEpochMillis,
                lastConnectedAtEpochMillis = device.lastConnectedAtEpochMillis,
            )
        )
    }

    override suspend fun removeTrust(fingerprint: String) = dao.delete(fingerprint)
}
