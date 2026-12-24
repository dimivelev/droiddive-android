package dev.droiddive.android.service

import dev.droiddive.android.task.PendingRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Asks the user to approve an action of the voice model. The worker's requests are in its TaskState. */
class DirectConfirmations(
    private val show: (PendingRequest?) -> Unit,
    /** False when no card can be shown; the action is then refused at once. */
    private val canShow: () -> Boolean,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private class Open(val id: String, val answer: CompletableDeferred<Boolean>)

    private val oneAtATime = Mutex()

    @Volatile
    private var open: Open? = null

    /** True only when the user approved. False after [timeoutMs], and nothing stays open if cancelled. */
    suspend fun ask(request: PendingRequest): Boolean =
        oneAtATime.withLock {
            if (!canShow()) return@withLock false
            val current = Open(request.id, CompletableDeferred())
            open = current
            try {
                show(request)
                withTimeoutOrNull(timeoutMs) { current.answer.await() } ?: false
            } finally {
                open = null
                show(null)
            }
        }

    /** False when that request is no longer open. */
    fun respond(requestId: String, approved: Boolean): Boolean {
        val current = open?.takeIf { it.id == requestId } ?: return false
        return current.answer.complete(approved)
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}
