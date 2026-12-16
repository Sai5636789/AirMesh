package com.airmesh.core.transfer

import com.airmesh.core.model.TransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferStateMachineTest {

    @Test
    fun `happy path transitions are valid`() {
        val path = listOf(
            TransferState.CREATED,
            TransferState.WAITING_FOR_ACCEPTANCE,
            TransferState.ACCEPTED,
            TransferState.PREPARING,
            TransferState.TRANSFERRING,
            TransferState.VERIFYING,
            TransferState.COMPLETED,
        )
        path.zipWithNext().forEach { (from, to) ->
            assertTrue("$from -> $to", TransferStateMachine.canTransition(from, to))
            assertEquals(to, TransferStateMachine.transition(from, to))
        }
    }

    @Test
    fun `multi file verification can return to transferring`() {
        assertTrue(
            TransferStateMachine.canTransition(
                TransferState.VERIFYING, TransferState.TRANSFERRING,
            )
        )
    }

    @Test
    fun `paused is never exposed until resumption exists`() {
        TransferState.entries.forEach { from ->
            assertFalse(
                "$from -> PAUSED must be invalid",
                TransferStateMachine.canTransition(from, TransferState.PAUSED),
            )
        }
    }

    @Test
    fun `terminal states are locked and invalid skips are ignored`() {
        listOf(
            TransferState.COMPLETED, TransferState.REJECTED,
            TransferState.CANCELLED, TransferState.FAILED,
        ).forEach { terminal ->
            TransferState.entries.forEach { to ->
                if (to != terminal) {
                    assertEquals(terminal, TransferStateMachine.transition(terminal, to))
                }
            }
        }
        // Cannot skip consent or verification.
        assertEquals(
            TransferState.CREATED,
            TransferStateMachine.transition(TransferState.CREATED, TransferState.TRANSFERRING),
        )
        assertEquals(
            TransferState.TRANSFERRING,
            TransferStateMachine.transition(TransferState.TRANSFERRING, TransferState.COMPLETED),
        )
    }
}
