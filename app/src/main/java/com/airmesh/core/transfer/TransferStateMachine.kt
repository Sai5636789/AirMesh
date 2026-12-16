package com.airmesh.core.transfer

import com.airmesh.core.model.TransferState

/**
 * Validated transfer lifecycle transitions.
 *
 * PAUSED exists in the domain enum for the future resumption milestone but
 * is never a valid target until genuine pause/resume is implemented, so the
 * UI can never present a pause state the engine cannot honour. Terminal
 * states have no outgoing transitions; a late callback or race can never
 * resurrect a finished transfer.
 */
object TransferStateMachine {

    private val allowed: Map<TransferState, Set<TransferState>> = mapOf(
        TransferState.CREATED to setOf(
            TransferState.WAITING_FOR_ACCEPTANCE,
            TransferState.PREPARING,
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.WAITING_FOR_ACCEPTANCE to setOf(
            TransferState.ACCEPTED,
            TransferState.REJECTED,
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.ACCEPTED to setOf(
            TransferState.PREPARING,
            TransferState.TRANSFERRING,
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.PREPARING to setOf(
            TransferState.TRANSFERRING,
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.TRANSFERRING to setOf(
            TransferState.VERIFYING,
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.VERIFYING to setOf(
            TransferState.COMPLETED,
            // Sequential multi-file transfers verify each file, then continue.
            TransferState.TRANSFERRING,
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.PAUSED to setOf(
            TransferState.CANCELLED,
            TransferState.FAILED,
        ),
        TransferState.COMPLETED to emptySet(),
        TransferState.REJECTED to emptySet(),
        TransferState.CANCELLED to emptySet(),
        TransferState.FAILED to emptySet(),
    )

    fun canTransition(from: TransferState, to: TransferState): Boolean =
        to != TransferState.PAUSED && to in (allowed[from] ?: emptySet())

    /**
     * Returns [to] when the transition is valid, otherwise keeps [from].
     * Re-asserting the current state is always a no-op success so duplicate
     * callbacks are harmless.
     */
    fun transition(from: TransferState, to: TransferState): TransferState = when {
        from == to -> from
        canTransition(from, to) -> to
        else -> from
    }
}
