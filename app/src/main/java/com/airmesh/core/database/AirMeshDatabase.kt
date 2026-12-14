package com.airmesh.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferState

class EnumConverters {
    @TypeConverter fun directionToString(v: TransferDirection): String = v.name
    @TypeConverter fun stringToDirection(v: String): TransferDirection = TransferDirection.valueOf(v)
    @TypeConverter fun stateToString(v: TransferState): String = v.name
    @TypeConverter fun stringToState(v: String): TransferState = TransferState.valueOf(v)
    @TypeConverter fun integrityToString(v: IntegrityStatus): String = v.name
    @TypeConverter fun stringToIntegrity(v: String): IntegrityStatus = IntegrityStatus.valueOf(v)
}

/** Initial schema version 1. No destructive fallback: future schema changes
 * ship explicit migrations. */
@Database(
    entities = [
        TransferSessionEntity::class,
        TransferFileEntity::class,
        TransferAttemptEntity::class,
        TrustedDeviceEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
@TypeConverters(EnumConverters::class)
abstract class AirMeshDatabase : RoomDatabase() {
    abstract fun transferSessionDao(): TransferSessionDao
    abstract fun transferFileDao(): TransferFileDao
    abstract fun transferAttemptDao(): TransferAttemptDao
    abstract fun trustedDeviceDao(): TrustedDeviceDao
}
