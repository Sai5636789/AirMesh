package com.airmesh.core.network

import com.airmesh.core.model.ConnectionState

/**
 * Valid connection-state transitions plus a generation guard.
 *
 * Every connection attempt gets a monotonically increasing generation.
 * Platform callbacks capture the generation they belong to; a callback from
 * an older attempt can never move a newer session's state.
 */
object ConnectionStateMachine {

    private val allowed: Map<ConnectionState, Set<ConnectionState>> = mapOf(
        ConnectionState.IDLE to setOf(
            ConnectionState.DISCOVERING,
            ConnectionState.CONNECTING,
            ConnectionState.FAILED,
        ),
        ConnectionState.DISCOVERING to setOf(
            ConnectionState.DEVICE_FOUND,
            ConnectionState.CONNECTING,
            ConnectionState.IDLE,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.DEVICE_FOUND to setOf(
            ConnectionState.DISCOVERING,
            ConnectionState.CONNECTING,
            ConnectionState.IDLE,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.CONNECTING to setOf(
            ConnectionState.GROUP_FORMED,
            ConnectionState.DISCONNECTING,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.GROUP_FORMED to setOf(
            ConnectionState.SOCKET_CONNECTING,
            ConnectionState.DISCONNECTING,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.SOCKET_CONNECTING to setOf(
            ConnectionState.AUTHENTICATING,
            ConnectionState.DISCONNECTING,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.AUTHENTICATING to setOf(
            ConnectionState.CONNECTED,
            ConnectionState.DISCONNECTING,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.CONNECTED to setOf(
            ConnectionState.DISCONNECTING,
            ConnectionState.DISCONNECTED,
            ConnectionState.FAILED,
        ),
        ConnectionState.DISCONNECTING to setOf(
            ConnectionState.DISCONNECTED,
            ConnectionState.IDLE,
            ConnectionState.FAILED,
        ),
        ConnectionState.DISCONNECTED to setOf(
            ConnectionState.IDLE,
            ConnectionState.DISCOVERING,
            ConnectionState.CONNECTING,
            ConnectionState.FAILED,
        ),
        ConnectionState.FAILED to setOf(
            ConnectionState.IDLE,
            ConnectionState.DISCOVERING,
            ConnectionState.CONNECTING,
            ConnectionState.DISCONNECTED,
        ),
    )

    fun canTransition(from: ConnectionState, to: ConnectionState): Boolean =
        from == to || to in allowed.getValue(from)

    /** Returns [to] when the transition is valid, otherwise keeps [from]. */
    fun transition(from: ConnectionState, to: ConnectionState): ConnectionState =
        if (canTransition(from, to)) to else from
}

/** Generation token source for discarding stale platform callbacks. */
class SessionGeneration {
    @Volatile
    private var current: Long = 0L

    @Synchronized
    fun next(): Long = ++current

    fun isCurrent(generation: Long): Boolean = generation == current

    @Synchronized
    fun invalidate(): Long = ++current
}
