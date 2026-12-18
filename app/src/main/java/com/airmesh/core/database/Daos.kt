package com.airmesh.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferState
import kotlinx.coroutines.flow.Flow

@Dao
interface TransferSessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: TransferSessionEntity)

    @Update
    suspend fun update(session: TransferSessionEntity)

    @Query("SELECT * FROM transfer_sessions ORDER BY startedAtEpochMillis DESC")
    fun observeAll(): Flow<List<TransferSessionEntity>>

    @Query("SELECT * FROM transfer_sessions ORDER BY startedAtEpochMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<TransferSessionEntity>>

    @Query("SELECT * FROM transfer_sessions WHERE transferId = :transferId")
    fun observeById(transferId: String): Flow<TransferSessionEntity?>

    @Query(
        "SELECT * FROM transfer_sessions WHERE state NOT IN " +
            "('COMPLETED','REJECTED','CANCELLED','FAILED') " +
            "ORDER BY startedAtEpochMillis DESC"
    )
    fun observeActive(): Flow<List<TransferSessionEntity>>

    @Query("UPDATE transfer_sessions SET state = :state, completedAtEpochMillis = :completedAt, errorMessage = :error WHERE transferId = :transferId")
    suspend fun updateState(transferId: String, state: TransferState, completedAt: Long?, error: String?)

    @Query("UPDATE transfer_sessions SET bytesTransferred = :bytes, totalBytes = :total WHERE transferId = :transferId")
    suspend fun updateProgress(transferId: String, bytes: Long, total: Long)

    @Query("UPDATE transfer_sessions SET integrityStatus = :integrity WHERE transferId = :transferId")
    suspend fun updateIntegrity(transferId: String, integrity: IntegrityStatus)

    @Query(
        "UPDATE transfer_sessions SET state = 'FAILED', " +
            "completedAtEpochMillis = :now, " +
            "errorMessage = 'Interrupted before completion; restart the transfer.' " +
            "WHERE state NOT IN ('COMPLETED','REJECTED','CANCELLED','FAILED')"
    )
    suspend fun failNonTerminal(now: Long): Int

    @Query("DELETE FROM transfer_sessions")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM transfer_sessions")
    suspend fun count(): Int
}

@Dao
interface TransferFileDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(files: List<TransferFileEntity>)

    @Query("SELECT * FROM transfer_files WHERE transferId = :transferId ORDER BY fileName")
    fun observeForTransfer(transferId: String): Flow<List<TransferFileEntity>>

    @Query("SELECT * FROM transfer_files WHERE transferId = :transferId ORDER BY fileName")
    suspend fun forTransfer(transferId: String): List<TransferFileEntity>

    @Query(
        "UPDATE transfer_files SET bytesTransferred = :bytes, integrityStatus = :integrity, " +
            "savedUri = COALESCE(:savedUri, savedUri) WHERE transferId = :transferId AND fileId = :fileId"
    )
    suspend fun updateResult(
        transferId: String,
        fileId: String,
        bytes: Long,
        integrity: IntegrityStatus,
        savedUri: String?,
    )
}

@Dao
interface TransferAttemptDao {
    @Insert
    suspend fun insert(attempt: TransferAttemptEntity): Long

    @Query("SELECT * FROM transfer_attempts WHERE transferId = :transferId ORDER BY startedAtEpochMillis")
    fun observeForTransfer(transferId: String): Flow<List<TransferAttemptEntity>>
}

@Dao
interface TrustedDeviceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: TrustedDeviceEntity)

    @Query("SELECT * FROM trusted_devices ORDER BY displayName")
    fun observeAll(): Flow<List<TrustedDeviceEntity>>

    @Query("SELECT * FROM trusted_devices ORDER BY displayName")
    suspend fun getAll(): List<TrustedDeviceEntity>

    @Query("SELECT * FROM trusted_devices WHERE fingerprint = :fingerprint")
    suspend fun byFingerprint(fingerprint: String): TrustedDeviceEntity?

    @Query("DELETE FROM trusted_devices WHERE fingerprint = :fingerprint")
    suspend fun delete(fingerprint: String)
}
