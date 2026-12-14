package com.airmesh.presentation

import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.DiscoveryUiState
import com.airmesh.domain.repositories.SettingsRepository
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.UserSettings
import com.airmesh.domain.usecases.ObserveActiveTransfersUseCase
import com.airmesh.domain.usecases.ObserveRecentTransfersUseCase
import com.airmesh.domain.usecases.ObserveSettingsUseCase
import com.airmesh.presentation.history.HistoryFilter
import com.airmesh.presentation.history.HistoryViewModel
import com.airmesh.domain.usecases.ClearHistoryUseCase
import com.airmesh.domain.usecases.ObserveHistoryUseCase
import com.airmesh.presentation.home.HomeViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun session(id: String, direction: TransferDirection, state: TransferState) =
        TransferSession(
            transferId = id,
            direction = direction,
            peerName = "Pixel",
            state = state,
            startedAtEpochMillis = 1000,
        )

    @Test
    fun `home state combines settings and history without inventing nearby count`() = runTest {
        val settingsRepo = mockk<SettingsRepository> {
            every { settings } returns flowOf(UserSettings(displayName = "Sai's Pixel"))
        }
        val historyRepo = mockk<TransferHistoryRepository> {
            every { observeActive() } returns flowOf(emptyList())
            every { observeRecent(any()) } returns flowOf(
                listOf(session("t1", TransferDirection.SENT, TransferState.COMPLETED))
            )
        }
        val discovery = mockk<DiscoveryRepository> {
            every { state } returns MutableStateFlow(DiscoveryUiState())
        }
        val viewModel = HomeViewModel(
            ObserveSettingsUseCase(settingsRepo),
            ObserveActiveTransfersUseCase(historyRepo),
            ObserveRecentTransfersUseCase(historyRepo),
            discovery,
        )
        backgroundScope.launch { viewModel.state.collect {} }
        advanceUntilIdle()
        val state = viewModel.state.value
        assertEquals("Sai's Pixel", state.displayName)
        assertEquals(1, state.recentTransfers.size)
        // Discovery has not run: no nearby count may be claimed.
        assertNull(state.nearbyCount)
    }

    @Test
    fun `history filter narrows sessions`() = runTest {
        val sessions = listOf(
            session("s1", TransferDirection.SENT, TransferState.COMPLETED),
            session("r1", TransferDirection.RECEIVED, TransferState.COMPLETED),
            session("f1", TransferDirection.SENT, TransferState.FAILED),
        )
        val historyRepo = mockk<TransferHistoryRepository> {
            every { observeHistory() } returns flowOf(sessions)
            coEvery { clearHistory() } returns Unit
        }
        val viewModel = HistoryViewModel(
            ObserveHistoryUseCase(historyRepo),
            ClearHistoryUseCase(historyRepo),
        )
        backgroundScope.launch { viewModel.state.collect {} }
        advanceUntilIdle()
        assertEquals(3, viewModel.state.value.sessions.size)

        viewModel.setFilter(HistoryFilter.RECEIVED)
        advanceUntilIdle()
        assertEquals(listOf("r1"), viewModel.state.value.sessions.map { it.transferId })

        viewModel.setFilter(HistoryFilter.FAILED)
        advanceUntilIdle()
        assertEquals(listOf("f1"), viewModel.state.value.sessions.map { it.transferId })
    }
}
