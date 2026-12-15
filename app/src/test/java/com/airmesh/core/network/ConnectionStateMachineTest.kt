package com.airmesh.core.network

import com.airmesh.core.model.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStateMachineTest {

    @Test
    fun `happy path transitions are valid`() {
        val path = listOf(
            ConnectionState.IDLE,
            ConnectionState.DISCOVERING,
            ConnectionState.DEVICE_FOUND,
            ConnectionState.CONNECTING,
            ConnectionState.GROUP_FORMED,
            ConnectionState.SOCKET_CONNECTING,
            ConnectionState.AUTHENTICATING,
            ConnectionState.CONNECTED,
            ConnectionState.DISCONNECTING,
            ConnectionState.DISCONNECTED,
            ConnectionState.IDLE,
        )
        path.zipWithNext().forEach { (from, to) ->
            assertTrue("$from -> $to", ConnectionStateMachine.canTransition(from, to))
            assertEquals(to, ConnectionStateMachine.transition(from, to))
        }
    }

    @Test
    fun `skipping stages is rejected and state is kept`() {
        assertFalse(
            ConnectionStateMachine.canTransition(ConnectionState.IDLE, ConnectionState.CONNECTED)
        )
        assertEquals(
            ConnectionState.IDLE,
            ConnectionStateMachine.transition(ConnectionState.IDLE, ConnectionState.CONNECTED),
        )
        assertFalse(
            ConnectionStateMachine.canTransition(
                ConnectionState.DISCOVERING,
                ConnectionState.AUTHENTICATING,
            )
        )
    }

    @Test
    fun `failure is reachable from every active state`() {
        listOf(
            ConnectionState.DISCOVERING,
            ConnectionState.CONNECTING,
            ConnectionState.GROUP_FORMED,
            ConnectionState.SOCKET_CONNECTING,
            ConnectionState.AUTHENTICATING,
            ConnectionState.CONNECTED,
        ).forEach { from ->
            assertTrue("$from -> FAILED", ConnectionStateMachine.canTransition(from, ConnectionState.FAILED))
        }
    }

    @Test
    fun `stale generations are not current`() {
        val generations = SessionGeneration()
        val first = generations.next()
        assertTrue(generations.isCurrent(first))
        val second = generations.next()
        assertFalse(generations.isCurrent(first))
        assertTrue(generations.isCurrent(second))
        generations.invalidate()
        assertFalse(generations.isCurrent(second))
    }
}
