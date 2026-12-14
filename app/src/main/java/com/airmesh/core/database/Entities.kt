package com.airmesh.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferState

/**
 * Room schema v1 (initial version; migrations will be added with
 * MigrationTestHelper coverage when the schema first changes).
 */

@Entity(tableName = "transfer_sessions")
data class TransferSessionEntity(
    @PrimaryKey val transferId: String,
    val direction: TransferDirection,
    val peerName: String,
    val peerFingerprint: String?,
    val state: TransferState,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val startedAtEpochMillis: Long,
    val completedAtEpochMillis: Long?,
    val integrityStatus: IntegrityStatus,
    val errorMessage: String?,
)

@Entity(
    tableName = "transfer_files",
    foreignKeys = [ForeignKey(
        entity = TransferSessionEntity::class,
        parentColumns = ["transferId"],
        childColumns = ["transferId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("transferId")],
)
data class TransferFileEntity(
    @PrimaryKey val fileId: String,
    val transferId: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val sha256: String?,
    val chunkSize: Int,
    val sourceUri: String?,
    val savedUri: String?,
    val bytesTransferred: Long,
    val integrityStatus: IntegrityStatus,
)

@Entity(
    tableName = "transfer_attempts",
    foreignKeys = [ForeignKey(
        entity = TransferSessionEntity::class,
        parentColumns = ["transferId"],
        childColumns = ["transferId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("transferId")],
)
data class TransferAttemptEntity(
    @PrimaryKey(autoGenerate = true) val attemptId: Long = 0,
    val transferId: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long?,
    val resultState: TransferState?,
    val errorMessage: String?,
)

@Entity(tableName = "trusted_devices")
data class TrustedDeviceEntity(
    @PrimaryKey val fingerprint: String,
    val displayName: String,
    val pairedAtEpochMillis: Long,
    val lastConnectedAtEpochMillis: Long?,
)
