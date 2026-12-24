package dev.droiddive.android.control

import kotlinx.coroutines.delay

/**
 * Counts UI change events and decides when the screen has gone quiet. No Android imports, so the
 * timing rules are JVM-testable with a fake [clock].
 *
 * [record] runs on the main thread for every event, so it only updates a few fields.
 */
class UiChangeTracker(private val clock: () -> Long) {
    private val lock = Any()
    private var sequence = 0L
    private var lastEventAt = 0L
    private var lastChangeSequence = 0L
    private var lastWindowSequence = 0L

    /** Time from which content events can be trusted to arrive, or null when not subscribed. */
    private var listeningSince: Long? = null

    fun record(newWindow: Boolean) {
        synchronized(lock) {
            sequence++
            lastChangeSequence = sequence
            lastEventAt = clock()
            if (newWindow) lastWindowSequence = sequence
        }
    }

    /** Call when content events are switched on or off. Repeated "on" calls keep the first time. */
    fun setListening(on: Boolean) {
        synchronized(lock) {
            if (!on) sequence++
            listeningSince = if (on) listeningSince ?: (clock() + SUBSCRIBE_GRACE_MS) else null
        }
    }

    /**
     * Two marks with the same sequence mean that nothing changed between them. The sequence is
     * therefore also raised when events may have been missed, although no change was seen.
     */
    fun mark(): UiChangeMark =
        synchronized(lock) {
            val now = clock()
            val listening = listeningSince
            if (listening == null || now < listening) sequence++
            UiChangeMark(sequence, now)
        }

    /**
     * Waits until no event has arrived for [quietMs], or [maxMs] has passed since this call.
     * With no event at all it waits [NO_CHANGE_WAIT_MS] before saying NO_CHANGE, because apps
     * often react later than [quietMs]. If content events were not flowing for the whole period,
     * silence proves nothing and the answer is UNKNOWN.
     */
    suspend fun awaitSettled(since: UiChangeMark, quietMs: Long, maxMs: Long): SettleResult {
        val startedAt = clock()
        val quiet = quietMs.coerceAtLeast(0L)
        val max = maxMs.coerceAtLeast(0L)
        while (true) {
            val now = clock()
            val waited = now - startedAt
            var change = UiChange.UNKNOWN
            var quietAt = 0L
            synchronized(lock) {
                val listening = listeningSince
                change = when {
                    lastWindowSequence > since.sequence -> UiChange.NEW_WINDOW
                    lastChangeSequence > since.sequence -> UiChange.CHANGED
                    listening != null && listening <= since.elapsedMs -> UiChange.NO_CHANGE
                    else -> UiChange.UNKNOWN
                }
                quietAt = if (lastChangeSequence > since.sequence) {
                    maxOf(lastEventAt, startedAt) + quiet
                } else {
                    startedAt + maxOf(quiet, NO_CHANGE_WAIT_MS)
                }
            }
            if (now >= quietAt) {
                return SettleResult(change, settled = change != UiChange.UNKNOWN, waitedMs = waited)
            }
            if (waited >= max) return SettleResult(change, settled = false, waitedMs = waited)
            delay(minOf(quietAt - now, max - waited, POLL_MS).coerceAtLeast(1L))
        }
    }

    companion object {
        const val NO_CHANGE_WAIT_MS = 800L
        const val SUBSCRIBE_GRACE_MS = 200L
        private const val POLL_MS = 50L
    }
}
