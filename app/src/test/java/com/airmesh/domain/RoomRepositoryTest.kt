package com.airmesh.domain

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.airmesh.core.database.AirMeshDatabase
import com.airmesh.data.repositories.RoomTransferHistoryRepository
import com.airmesh.data.repositories.RoomTrustedDeviceRepository
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.model.TrustedDevice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomRepositoryTest {

    private lateinit var db: AirMeshDatabase
    private lateinit var history: RoomTransferHistoryRepository
    private lateinit var trusted: RoomTrustedDeviceRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AirMeshDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        history = RoomTransferHistoryRepository(
            db.transferSessionDao(), db.transferFileDao(), db.transferAttemptDao(),
        )
        trusted = RoomTrustedDeviceRepository(db.trustedDeviceDao())
    }

    @After
    fun tearDown() = db.close()

    private fun session(id: String, state: TransferState, startedAt: Long) = TransferSession(
        transferId = id,
        direction = TransferDirection.SENT,
        peerName = "Pixel 8",
        state = state,
        files = listOf(
            FileMetadata(
                fileId = "$id-file",
                fileName = "report.pdf",
                mimeType = "application/pdf",
                fileSize = 2048,
            )
        ),
        bytesTransferred = 2048,
        totalBytes = 2048,
        startedAtEpochMillis = startedAt,
        integrityStatus = IntegrityStatus.VERIFIED,
    )

    @Test
    fun `history persists sessions with files and observes newest first`() = runTest {
        history.recordSession(session("t1", TransferState.COMPLETED, 1000))
        history.recordSession(session("t2", TransferState.TRANSFERRING, 2000))

        val all = history.observeHistory().first()
        assertEquals(listOf("t2", "t1"), all.map { it.transferId })

        val withFiles = history.observeSession("t1").first()
        assertEquals(1, withFiles?.files?.size)
        assertEquals("report.pdf", withFiles?.files?.first()?.fileName)
        assertEquals(IntegrityStatus.VERIFIED, withFiles?.integrityStatus)
    }

    @Test
    fun `active excludes terminal states and cancel updates state`() = runTest {
        history.recordSession(session("t1", TransferState.COMPLETED, 1000))
        history.recordSession(session("t2", TransferState.TRANSFERRING, 2000))

        assertEquals(
            listOf("t2"),
            history.observeActive().first().map { it.transferId },
        )

        history.updateState("t2", TransferState.CANCELLED)
        assertTrue(history.observeActive().first().isEmpty())
        assertEquals(
            TransferState.CANCELLED,
            history.observeSession("t2").first()?.state,
        )
    }

    @Test
    fun `clear history removes sessions and cascades files`() = runTest {
        history.recordSession(session("t1", TransferState.COMPLETED, 1000))
        history.clearHistory()
        assertTrue(history.observeHistory().first().isEmpty())
        assertNull(history.observeSession("t1").first())
    }

    @Test
    fun `trusted devices persist and removal revokes trust`() = runTest {
        val device = TrustedDevice(
            fingerprint = "ab".repeat(32),
            displayName = "Pixel 8",
            pairedAtEpochMillis = 1000,
            lastConnectedAtEpochMillis = 2000,
        )
        trusted.trust(device)
        assertEquals(device, trusted.findByFingerprint(device.fingerprint))
        assertEquals(1, trusted.observeTrustedDevices().first().size)

        trusted.removeTrust(device.fingerprint)
        assertNull(trusted.findByFingerprint(device.fingerprint))
        assertTrue(trusted.observeTrustedDevices().first().isEmpty())
    }
}
