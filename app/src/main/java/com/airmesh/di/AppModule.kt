package com.airmesh.di

import android.content.Context
import androidx.room.Room
import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.database.AirMeshDatabase
import com.airmesh.core.network.SecurePeerTransport
import com.airmesh.core.security.DeviceIdentityProvider
import com.airmesh.core.network.PeerTransport
import com.airmesh.core.transfer.FileTransferEngine
import com.airmesh.core.transfer.IncomingFileStore
import com.airmesh.core.transfer.OutgoingPreparer
import com.airmesh.core.transfer.TransferConfig
import com.airmesh.data.discovery.WifiDirectDiscoveryRepository
import com.airmesh.data.repositories.DataStoreSettingsRepository
import com.airmesh.data.repositories.RoomTransferHistoryRepository
import com.airmesh.data.repositories.RoomTrustedDeviceRepository
import com.airmesh.data.repositories.SafSelectedFilesRepository
import com.airmesh.data.transfer.AndroidIncomingFileStore
import com.airmesh.data.transfer.SafOutgoingPreparer
import com.airmesh.data.security.AndroidDeviceIdentity
import com.airmesh.data.transfer.TransferCoordinator
import com.airmesh.services.AndroidTransferServiceLauncher
import com.airmesh.services.TransferServiceLauncher
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.SelectedFilesRepository
import com.airmesh.domain.repositories.SettingsRepository
import com.airmesh.domain.repositories.TransferController
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.TrustedDeviceRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    fun dispatchers(): DispatcherProvider = DispatcherProvider()

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AirMeshDatabase =
        Room.databaseBuilder(context, AirMeshDatabase::class.java, "airmesh.db")
            .build()

    @Provides fun transferSessionDao(db: AirMeshDatabase) = db.transferSessionDao()
    @Provides fun transferFileDao(db: AirMeshDatabase) = db.transferFileDao()
    @Provides fun transferAttemptDao(db: AirMeshDatabase) = db.transferAttemptDao()
    @Provides fun trustedDeviceDao(db: AirMeshDatabase) = db.trustedDeviceDao()

    @Provides fun transferConfig(): TransferConfig = TransferConfig()

    @Provides
    @Singleton
    fun transferEngine(
        dispatchers: DispatcherProvider,
        config: TransferConfig,
    ): FileTransferEngine = FileTransferEngine(dispatchers, config)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds abstract fun transferHistory(impl: RoomTransferHistoryRepository): TransferHistoryRepository
    @Binds abstract fun trustedDevices(impl: RoomTrustedDeviceRepository): TrustedDeviceRepository
    @Binds abstract fun settings(impl: DataStoreSettingsRepository): SettingsRepository
    @Binds abstract fun discovery(impl: WifiDirectDiscoveryRepository): DiscoveryRepository
    // Production transport is mutually-authenticated TLS. The plain TCP
    // transport exists only for isolated tests and is never bound here.
    @Binds abstract fun peerTransport(impl: SecurePeerTransport): PeerTransport
    @Binds abstract fun deviceIdentity(impl: AndroidDeviceIdentity): DeviceIdentityProvider
    @Binds abstract fun transferServiceLauncher(
        impl: AndroidTransferServiceLauncher,
    ): TransferServiceLauncher
    @Binds abstract fun selectedFiles(impl: SafSelectedFilesRepository): SelectedFilesRepository
    @Binds abstract fun incomingFileStore(impl: AndroidIncomingFileStore): IncomingFileStore
    @Binds abstract fun outgoingPreparer(impl: SafOutgoingPreparer): OutgoingPreparer
    @Binds abstract fun transferController(impl: TransferCoordinator): TransferController
}
