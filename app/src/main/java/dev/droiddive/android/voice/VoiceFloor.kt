package dev.droiddive.android.voice

import dev.droiddive.android.agent.StopPhraseDetector

/**
 * Knows who is speaking, and what the user said since the last task event.
 *
 * Text from a task can quote the screen, so it must never start, change or approve anything. That
 * needs words of the user which began after the text reached the voice model. [order] numbers these
 * moments, so that they compare exactly. When a transcript cannot be dated it counts as too old.
 */
internal class VoiceFloor(
    private val nowMs: () -> Long,
    private val isPlaying: () -> Boolean,
) {
    /** One utterance or typed message. One turn allows one start, update or approval. */
    class UserTurn(val began: Long, val typed: Boolean, val joined: Boolean) {
        val text = StringBuilder()
        var used = false
        var answered = false
        var madeCalls = false
        var duringModel = false
        var directActions = 0

        /** The first thing the user said after a question, with nothing said by the model in between. */
        var firstReply = false
        var lastTextAtMs = 0L
    }

    private class Onset(val order: Long, val atMs: Long, val duringModel: Boolean) {
        var endedAtMs: Long? = null
    }

    /** How a spoken event is going. */
    enum class Speech { RUNNING, HEARD, CUT }

    private class Speaking(val isRequest: Boolean) {
        var output = false
        var complete = false
        var cut = false
    }

    enum class Verdict { YES, NO, UNCLEAR, NOT_HEARD }

    private val lock = Any()

    // Guarded by lock.
    private var order = 0L
    private var lastEvent = 0L
    private var lastMarkAtMs = LONG_AGO
    private var connected = false
    private var turn: UserTurn? = null
    private var turnOpen = false
    private var closedAtMs = LONG_AGO
    private var onset: Onset? = null
    private var userAudible = false
    private var soundEndedAtMs = LONG_AGO
    private var soundWithoutWords = false
    private var modelBusy = false
    private var modelActiveAtMs = LONG_AGO
    private var lastActivityAtMs = LONG_AGO
    private var generationCut = false
    private var separate = false
    private var openCalls = 0
    private var speaking: Speaking? = null

    /** A question was heard and nobody has replied yet. Only the reply to it can approve. */
    private var awaitingReply = false

    /** When the model first spoke after that question, or null. */
    private var spokeAfterQuestion: Long? = null

    // ---- What the session reports ----------------------------------------------------------------

    fun connected() = synchronized(lock) { connected = true }

    /** Nothing said before counts any more; the user has to say it again. */
    fun disconnected() {
        synchronized(lock) {
            connected = false
            lastEvent = ++order
            turn = null
            turnOpen = false
            onset = null
            userAudible = false
            awaitingReply = false
            modelBusy = false
            generationCut = false
            separate = false
            speaking?.cut = true
        }
    }

    fun speech(audible: Boolean) {
        synchronized(lock) {
            if (audible == userAudible) return
            userAudible = audible
            val now = nowMs()
            if (!audible) {
                soundEndedAtMs = now
                onset?.endedAtMs = now
                return
            }
            soundWithoutWords = true
            lastActivityAtMs = now
            // A pause within a sentence that the model has not reacted to does not start a new turn.
            if (turnOpen && turn?.answered == false && turn?.typed == false) return
            onset = Onset(++order, now, modelBusy)
        }
    }

    fun transcript(fragment: String) {
        val playing = isPlaying()
        synchronized(lock) {
            val now = nowMs()
            if (fragment.isNotBlank()) soundWithoutWords = false
            val current = turn
            val start = onset?.takeIf { it.endedAtMs?.let { end -> now - end < ONSET_VALID_MS } ?: true }
            val sameTurn =
                current != null && !current.typed && !separate && !(start != null && current.answered) &&
                    (turnOpen || (start == null && now - closedAtMs < LATE_TRANSCRIPT_MS))
            if (sameTurn) {
                current.text.append(fragment)
                if (fragment.isNotBlank()) {
                    current.lastTextAtMs = now
                    lastActivityAtMs = now
                }
                return
            }
            if (fragment.isBlank()) return
            lastActivityAtMs = now
            val began =
                when {
                    start != null -> start.order
                    playing || now - lastMarkAtMs < LATE_TRANSCRIPT_MS -> TOO_OLD
                    else -> ++order
                }
            val joined = current != null && !current.typed && now - current.lastTextAtMs < JOINED_MS
            open(
                UserTurn(began, typed = false, joined = joined).also {
                    it.duringModel = start?.duringModel == true
                    it.answered = !it.duringModel && (modelBusy || openCalls > 0)
                    it.madeCalls = openCalls > 0
                },
                fragment,
                now,
            )
        }
    }

    fun typed(text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            val now = nowMs()
            lastActivityAtMs = now
            open(UserTurn(++order, typed = true, joined = false).also { it.duringModel = modelBusy }, text, now)
        }
    }

    private fun open(new: UserTurn, text: String, now: Long) {
        new.text.append(text)
        new.lastTextAtMs = now
        new.firstReply = awaitingReply && spokeAfterQuestion.let { it == null || new.began < it }
        awaitingReply = false
        turn = new
        turnOpen = true
        onset = null
        separate = false
        speaking?.let { if (it.isRequest) it.cut = true }
    }

    fun modelOutput() {
        synchronized(lock) {
            modelActive()
            speaking?.output = true
            if (awaitingReply && spokeAfterQuestion == null) spokeAfterQuestion = ++order
        }
    }

    fun callsArrived(count: Int) {
        synchronized(lock) {
            modelActive()
            openCalls += count
            turn?.madeCalls = true
        }
    }

    fun callsHandled(count: Int) {
        synchronized(lock) {
            openCalls -= count
            modelActiveAtMs = nowMs()
        }
    }

    private fun modelActive() {
        modelActiveAtMs = nowMs()
        if (!modelBusy) {
            modelBusy = true
            generationCut = false
            turn?.duringModel = false
        }
        turn?.let { if (!it.duringModel) it.answered = true }
    }

    fun interrupted() {
        synchronized(lock) {
            lastActivityAtMs = nowMs()
            modelBusy = false
            generationCut = true
            // What the user says now is not the end of what the model was answering.
            if (turn?.answered == true || !turnOpen) separate = true
            speaking?.cut = true
        }
    }

    fun turnComplete(inProgress: Boolean) {
        synchronized(lock) {
            val now = nowMs()
            modelActiveAtMs = now
            lastActivityAtMs = now
            if (inProgress) return
            modelBusy = false
            speaking?.let { if (it.output) it.complete = true else it.cut = true }
            // The end of an answer that the user talked over says nothing about the new words.
            if (generationCut || turn?.duringModel == true) {
                generationCut = false
                turn?.duringModel = false
            } else {
                close(now)
            }
        }
    }

    private fun close(now: Long) {
        if (!turnOpen) return
        turnOpen = false
        closedAtMs = now
    }

    /** Ends what the server never ended. Call regularly while [isBusy]. */
    fun tick() {
        val playing = isPlaying()
        synchronized(lock) {
            val now = nowMs()
            if (playing) lastActivityAtMs = now
            if (modelBusy && !playing && openCalls == 0 && now - modelActiveAtMs > STALLED_MS) {
                modelBusy = false
                speaking?.let { if (!it.complete) it.cut = true }
            }
            val last = maxOf(turn?.lastTextAtMs ?: 0L, modelActiveAtMs)
            if (turnOpen && !modelBusy && openCalls == 0 && now - last > STALLED_MS) close(now)
        }
    }

    // ---- Events ----------------------------------------------------------------------------------

    fun canTake(): Boolean {
        val playing = isPlaying()
        return synchronized(lock) { isFree(playing) }
    }

    /** Reserves the silence for one event. Everything said before is too old from now on. */
    fun take(speak: Boolean, isRequest: Boolean): Boolean {
        val playing = isPlaying()
        synchronized(lock) {
            if (!isFree(playing)) return false
            lastEvent = ++order
            lastMarkAtMs = nowMs()
            if (isRequest) awaitingReply = false
            if (speak) {
                modelBusy = true
                modelActiveAtMs = lastMarkAtMs
                generationCut = false
                speaking = Speaking(isRequest)
            }
            return true
        }
    }

    /** The event could not be sent. */
    fun giveBack() {
        synchronized(lock) {
            if (speaking != null) modelBusy = false
            speaking = null
        }
    }

    fun speechState(): Speech {
        val playing = isPlaying()
        return synchronized(lock) {
            val now = speaking
            when {
                now == null || now.cut -> Speech.CUT
                now.complete && !playing -> Speech.HEARD
                else -> Speech.RUNNING
            }
        }
    }

    /** Ends the spoken event and returns the moment from which an answer to it counts. */
    fun finishSpeech(questionHeard: Boolean): Long =
        synchronized(lock) {
            speaking = null
            lastMarkAtMs = nowMs()
            if (questionHeard) {
                awaitingReply = true
                spokeAfterQuestion = null
            }
            ++order
        }

    /** True if a yes can no longer refer to the last question, which then has to be asked again. */
    fun needsNewQuestion(): Boolean =
        synchronized(lock) { !awaitingReply || (spokeAfterQuestion != null && !onsetPending(nowMs())) }

    private fun isFree(playing: Boolean): Boolean {
        val now = nowMs()
        return connected && !modelBusy && openCalls == 0 && !turnOpen && !playing && speaking == null &&
            !onsetPending(now) && now - lastActivityAtMs >= QUIET_MS
    }

    /** Sound that may still turn out to be words. */
    private fun onsetPending(now: Long): Boolean {
        val start = onset ?: return false
        val end = start.endedAtMs ?: return now - start.atMs < LONGEST_UNHEARD_MS
        return now - end < NO_TRANSCRIPT_MS
    }

    fun isBusy(): Boolean =
        synchronized(lock) { turnOpen || modelBusy || openCalls > 0 || onsetPending(nowMs()) }

    /** While true, the task should start no new action. */
    fun wantsHold(): Boolean =
        synchronized(lock) {
            val now = nowMs()
            val sound = onset?.let { now - it.atMs < NO_TRANSCRIPT_MS } == true
            sound || (turnOpen && !(turn?.madeCalls == true && openCalls == 0))
        }

    // ---- What the user's words allow -------------------------------------------------------------

    /** Uses up the present turn, for one start or update. Null if it does not count. */
    fun use(): UserTurn? =
        synchronized(lock) { current()?.takeIf { !it.used }?.also { it.used = true } }

    fun release(unused: UserTurn) = synchronized(lock) { unused.used = false }

    /** For opening an app, Back and Home: several may belong to one request, but not without end. */
    fun useForDirectAction(): Boolean =
        synchronized(lock) {
            val now = current()?.takeIf { !it.used && it.directActions < MAX_DIRECT_ACTIONS } ?: return false
            now.directActions++
            true
        }

    private fun current(): UserTurn? =
        turn?.takeIf { it.began > lastEvent && it.text.isNotBlank() && !StopPhraseDetector.isStop(it.text.toString()) }

    /** True once neither words nor sound came for a while, so that "yes, but" is not read as "yes". */
    fun isSettled(sinceMs: Long): Boolean =
        synchronized(lock) {
            val now = turn
            if (now?.typed == true) return true
            val quietSince = maxOf(sinceMs, now?.lastTextAtMs ?: 0L, soundEndedAtMs)
            !userAudible && nowMs() - quietSince >= LATE_TRANSCRIPT_MS &&
                !(soundWithoutWords && nowMs() - soundEndedAtMs < NO_TRANSCRIPT_MS)
        }

    /** Reads the present turn as an answer to a question that was heard at [heard]. A clear answer uses it up. */
    fun verdict(heard: Long, match: (String) -> Boolean?): Verdict =
        synchronized(lock) {
            val now = turn
            if (now == null || now.used || now.began <= heard || now.text.isBlank()) return Verdict.NOT_HEARD
            val yes = match(now.text.toString()) ?: return Verdict.UNCLEAR
            // A yes may belong to something else that was said since. A no does no harm.
            if (yes && (now.joined || !now.firstReply)) return Verdict.UNCLEAR
            now.used = true
            if (yes) Verdict.YES else Verdict.NO
        }

    companion object {
        /** How long a transcript may lag behind. */
        const val LATE_TRANSCRIPT_MS = 1_000L

        /** A sound without a transcript after this time was not speech. */
        const val NO_TRANSCRIPT_MS = 1_500L
        const val QUIET_MS = 500L
        const val STALLED_MS = 15_000L
        const val MAX_DIRECT_ACTIONS = 5
        private const val LONGEST_UNHEARD_MS = 8_000L
        private const val ONSET_VALID_MS = 5_000L

        /** Turns closer than this may be one sentence that was cut in two. */
        private const val JOINED_MS = 2_000L
        private const val TOO_OLD = 0L
        private const val LONG_AGO = Long.MIN_VALUE / 2
    }
}
