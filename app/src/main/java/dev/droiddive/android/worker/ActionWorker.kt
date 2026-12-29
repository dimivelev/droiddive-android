package dev.droiddive.android.worker

import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.control.ActionGate
import dev.droiddive.android.control.ActionPermit
import dev.droiddive.android.control.ActionRisk
import dev.droiddive.android.control.GateStatus
import dev.droiddive.android.control.PhoneAction
import dev.droiddive.android.control.ScreenFacts
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.worker.model.ModelReply
import dev.droiddive.android.worker.model.ModelRequest
import dev.droiddive.android.worker.model.WorkerModel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/** What the user did with a card. */
sealed interface UserReply {
    data object Approved : UserReply

    data object Declined : UserReply

    data class Answer(val text: String, val ownWords: Boolean) : UserReply

    data object None : UserReply
}

/** The coordinator, as the worker sees it. */
interface WorkerHost {
    /** False once the task was stopped or paused, or its goal changed. Cheap and lock-free. */
    fun isCurrent(): Boolean

    fun progress(step: Int, status: String)

    /** Waits, for a limited time, while the user is speaking. */
    suspend fun awaitRelease()

    /** Shows a card and waits for the user, for a limited time. */
    suspend fun ask(request: PendingRequest): UserReply

    /** The step that the user was asked to do is over, as the app saw by itself. Closes its card. */
    fun stepIsOver(requestId: String)
}

sealed interface WorkerEnd {
    val message: String

    data class Completed(override val message: String, val verified: Boolean) : WorkerEnd

    data class Failed(override val message: String) : WorkerEnd

    data class Stopped(override val message: String) : WorkerEnd
}

/**
 * Observe, decide, gate, act, observe again, until the goal is reached or a limit is hit.
 *
 * With [allowControlsOnly] the user chose to work without pictures: none is ever sent, even if the
 * screen could be captured.
 */
class ActionWorker(
    private val model: WorkerModel,
    private val screen: WorkerScreen,
    private val gate: ActionGate,
    private val allowControlsOnly: Boolean,
    private val nowMs: () -> Long,
) {
    private class Ended(val end: WorkerEnd) : Exception()

    suspend fun run(sessionId: String, memory: TaskMemory, mode: TaskMode, host: WorkerHost): WorkerEnd =
        Run(sessionId, memory, mode, host).loop()

    private inner class Run(val sessionId: String, val memory: TaskMemory, val mode: TaskMode, val host: WorkerHost) {
        /** Start of the present stretch of work; null while the user is being asked. */
        private var workingSince: Long? = null
        private var withoutChange = 0
        private var invalid = 0
        private var replanned = false
        private val repeats = HashMap<String, Int>()
        private val knownScreens = HashSet<String>()

        /** The latest actions. */
        private val trail = ArrayList<Step>()

        /** The round that the model was already warned about. */
        private var knownRound: Set<Step>? = null

        suspend fun loop(): WorkerEnd {
            workingSince = nowMs()
            try {
                var seen = observe(null)
                while (true) seen = step(seen)
            } catch (ended: Ended) {
                return ended.end
            } finally {
                pauseClock()
            }
        }

        private suspend fun step(seen: Seen): Seen {
            if (seen.observation.frame == FrameStatus.BLOCKED) {
                protectedScreen(seen)
                return observe(null)
            }
            if (seen.observation.jpeg == null && !allowControlsOnly) {
                delay(RETRY_CAPTURE_MS)
                val again = observe(null)
                if (again.observation.jpeg == null && again.observation.frame != FrameStatus.BLOCKED) {
                    end(WorkerEnd.Failed("DroidDive could not take a picture of the screen."))
                }
                return again
            }
            if (memory.steps >= MAX_STEPS) end(WorkerEnd.Failed("The limit of $MAX_STEPS steps was reached.${progressNote()}"))
            memory.steps++
            host.progress(memory.steps, "Deciding what to do")

            val reply = withTimeoutOrNull(timeLeft()) { model.decide(request(seen)) } ?: outOfTime()
            val call = when (reply) {
                is ModelReply.Failed -> end(WorkerEnd.Failed(reply.userMessage))
                is ModelReply.Action -> reply.call
            }
            if (reply.ignoredCalls > 0) note("${reply.ignoredCalls} further tool calls were not executed. Send one at a time.")

            val action = try {
                WorkerActions.parse(call, seen.observation.observationId, seen.controls, mode).also { invalid = 0 }
            } catch (e: InvalidActionException) {
                note("Your last tool call was invalid and not executed: ${e.message}")
                if (++invalid >= MAX_INVALID) end(WorkerEnd.Failed("The model's answers could not be used."))
                return seen
            }
            WorkerActions.note(call)?.let(memory::addNote)
            return when (action) {
                is WorkerAction.Finish -> end(finish(action, seen))
                is WorkerAction.AskUser -> {
                    question(action.question)
                    observe(null)
                }
                is WorkerAction.ReadAll -> {
                    if (isStuck(action.toString(), Step("Read all", seen.outline), seen)) return unstick()
                    readAll(action.at, seen)
                }
                is WorkerAction.Wait -> {
                    if (isStuck(action.toString(), Step("Wait", seen.outline), seen)) return unstick()
                    val mark = screen.mark()
                    host.progress(memory.steps, "Waiting")
                    delay(action.ms)
                    observe(mark).also { note("Waited ${action.ms} ms: ${it.change()}.") }
                }
                is WorkerAction.Phone -> {
                    if (isStuck(describe(action.action, null), stepOf(action.action, seen), seen)) return unstick()
                    act(action, seen)
                }
            }
        }

        private suspend fun act(wanted: WorkerAction.Phone, seen: Seen): Seen {
            val action = wanted.action
            val what = describe(action, seen.controls)
            if (seen.facts == null) {
                note("$what: not executed. The screen could not be read.")
                return observe(null)
            }
            host.progress(memory.steps, status(action))
            val mark = screen.mark()
            // Written first: if the task is changed during the action, the next request must know.
            val interrupted = "$what: sent, but interrupted. It may have gone through; check the screen before repeating it."
            val line = memory.log.size
            note(interrupted)
            memory.mayHaveActed = true

            /** Waits for the user before anything is sent. If the task is changed meanwhile, nothing was done. */
            suspend fun <T> beforeSending(wait: suspend () -> T): T {
                memory.mayHaveActed = false
                memory.log[line] = "$what: not done, the task was interrupted before it."
                return wait().also {
                    memory.log[line] = interrupted
                    memory.mayHaveActed = true
                }
            }
            val permit = ActionPermit(
                isCurrent = host::isCurrent,
                typedText = { memory.typedText },
                confirm = { request -> beforeSending { approve(request) } },
                needsConfirmation = wanted.needsConfirmation,
                observed = seen.facts,
                lookOnly = mode == TaskMode.LOOK,
                awaitTurn = { beforeSending { awaitTurn() } },
            )
            val outcome = gate.perform(action, permit)
            val result = outcome.result
            val uncertain = result.data["may_have_executed"] == JsonPrimitive(true) || result.data["entered"] == JsonPrimitive(true)
            memory.mayHaveActed = outcome.status == GateStatus.EXECUTED && uncertain

            when (outcome.status) {
                GateStatus.DO_IT_YOURSELF -> {
                    memory.log[line] = "$what: not done, this is a step for the user."
                    handOver(result.message, seen.controls.app)
                    return observe(null)
                }
                GateStatus.REJECTED -> {
                    memory.log[line] = "$what: the user did not approve this. Do not try it again in any way."
                    return observe(null)
                }
                GateStatus.REFUSED, GateStatus.STALE -> {
                    memory.log[line] = "$what: not executed. ${result.message}"
                    return observe(null)
                }
                GateStatus.EXECUTED -> Unit
            }
            val next = observe(mark)
            val how = when {
                result.ok -> "done"
                uncertain -> "unclear. ${result.message}"
                else -> "failed. ${result.message}"
            }
            memory.log[line] = "$what: $how; ${next.change()}."
            when (next.observation.change) {
                UiChange.NO_CHANGE -> withoutChange++
                UiChange.CHANGED, UiChange.NEW_WINDOW -> {
                    withoutChange = 0
                    // Going back and forth between known screens is not progress.
                    if (next.fingerprint !in knownScreens) replanned = false
                }
                UiChange.UNKNOWN -> Unit
            }
            knownScreens.add(next.fingerprint)
            return if (withoutChange >= MAX_WITHOUT_CHANGE) unstick(next) else next
        }

        private suspend fun awaitTurn() {
            pauseClock()
            host.awaitRelease()
            workingSince = nowMs()
        }

        // ---- Reading ---------------------------------------------------------------------------

        /** Scrolls down and collects the texts, without a model call for each screen. */
        private suspend fun readAll(at: Pair<Int, Int>?, start: Seen): Seen {
            val facts = start.facts
            if (facts == null) {
                note("Read all: not done. The screen could not be read.")
                return observe(null)
            }
            host.progress(memory.steps, "Reading")
            // Both are written first: if the task is changed meanwhile, what was read is not lost.
            val line = memory.log.size
            note("Read all: interrupted.")
            val reading = Reading(start.controls.app)
            memory.readings.add(reading)

            var spot = ReadingSpot.find(facts, at)
            var seen = start
            var screens = 1
            var nothingNew = 0
            var lastNewAt = nowMs()
            val until = timeLeft() - MAX_READ_MS
            reading.add(spot.texts())

            /** Moves on by one screen. Returns why it cannot go on, or null. */
            suspend fun next(): String? {
                if (reading.texts.isEmpty()) {
                    // Still loading. Scrolling now could skip the first texts when they come.
                    seen = observe(null)
                } else {
                    val mark = screen.mark()
                    val permit = ActionPermit(
                        isCurrent = host::isCurrent,
                        typedText = { memory.typedText },
                        confirm = { false },
                        observed = seen.facts,
                        lookOnly = mode == TaskMode.LOOK,
                        awaitTurn = { awaitTurn() },
                    )
                    val outcome = gate.perform(spot.scroll(), permit)
                    if (outcome.status != GateStatus.EXECUTED || !outcome.result.ok) return "Scrolling failed: ${outcome.result.message}"
                    seen = observe(mark)
                }
                if (seen.observation.frame == FrameStatus.BLOCKED || screen.protectedBy() != null) return "A protected screen opened."
                val now = seen.facts?.takeIf { seen.observation.controls != null } ?: return "The screen could not be read."
                val later = spot.on(now) ?: return LIST_GONE
                val texts = later.texts()
                if (!spot.isWhere(later) && !reading.continues(texts)) return LIST_GONE
                spot = later
                screens++
                if (reading.add(texts)) {
                    nothingNew = 0
                    lastNewAt = nowMs()
                } else {
                    nothingNew++
                    delay(LOOK_AGAIN_MS)
                }
                return null
            }

            var problem: String? = null
            // More may still be loading, so two looks in a short time are not enough.
            while (problem == null && (nothingNew < 2 || nowMs() - lastNewAt < LOAD_MORE_MS)) {
                val left = timeLeft()
                problem = when {
                    screens >= MAX_READ_SCREENS || reading.chars >= MAX_READ_CHARS -> "The limit for one reading was reached; read_all again goes on from here."
                    left <= until || left <= ANSWER_TIME_MS -> "There was no more time to read."
                    else -> next()
                }
            }
            reading.outcome = when {
                problem != null -> "$problem This is not everything."
                reading.texts.isEmpty() -> "Nothing was found to read."
                reading.hasGaps -> "Nothing more appeared further down, but some texts in between may be missing."
                else -> "Nothing more appeared further down."
            }
            memory.keep(reading)
            memory.log[line] = "Read all: ${reading.texts.size} texts from $screens screens. ${reading.outcome}".replace('\n', ' ')
            withoutChange = 0
            return if (problem == null) seen else observe(null)
        }

        // ---- Limits ----------------------------------------------------------------------------

        /** True when the action must not be tried once more: too often on this very screen, or in a round. */
        private fun isStuck(action: String, step: Step, seen: Seen): Boolean {
            val count = repeats.merge("$action\n${seen.fingerprint}", 1, Int::plus) ?: 1
            trail.add(step)
            return count >= MAX_REPEATS || round() != null
        }

        /**
         * The round that was just done twice and now starts again, although numbers on the screen
         * changed. Such numbers are often the progress itself, so only a round that enters a text
         * field and leaves it without sending anything counts. [repeats] finds every round without
         * changes.
         */
        private fun round(): List<Step>? = (2..MAX_ROUND).firstNotNullOfOrNull { length ->
            val latest = trail.takeLast(2 * length + 1)
            latest.takeLast(length).takeIf {
                latest.size == 2 * length + 1 && latest.drop(length) == latest.dropLast(length) && leavesField(it)
            }
        }

        private fun leavesField(round: List<Step>): Boolean = round.none { it.submits } && round.indices.any { index ->
            // The round has no beginning, so it is read on from its end.
            val after = (round + round).drop(index + 1).take(round.size)
            // Going back may close only the keyboard. Then the field is still there and can be sent.
            round[index].entersField && after.first().leaves && after.firstOrNull { !it.leaves }?.hasField == false
        }

        /** First a hint to plan again; if that does not help, the user decides. */
        private suspend fun unstick(seen: Seen? = null): Seen {
            withoutChange = 0
            repeats.clear()
            val round = round()
            val warned = if (round == null) replanned else round.toSet() == knownRound
            // The last round stays: after the hint, one more is enough to ask the user.
            val lastRound = if (round == null || warned) emptyList() else trail.dropLast(1).takeLast(round.size)
            trail.clear()
            trail.addAll(lastRound)
            knownRound = if (warned) null else round?.toSet() ?: knownRound
            if (!warned) {
                replanned = true
                note("You are not making progress. Do not repeat these actions. Choose a different way.")
                return seen ?: observe(null)
            }
            replanned = false
            question(if (round == null) "I am stuck and nothing changes on the screen. What should I do?" else "I keep doing the same steps without getting further. What should I do?")
            return observe(null)
        }

        private fun timeLeft(): Long {
            val since = workingSince
            val worked = memory.workedMs + if (since == null) 0L else nowMs() - since
            return (MAX_WORK_MS - worked).also { if (it <= 0L) outOfTime() }
        }

        private fun outOfTime(): Nothing = end(WorkerEnd.Failed("The time limit of ${MAX_WORK_MS / 60_000} minutes was reached.${progressNote()}"))

        private fun progressNote(): String = " ${memory.steps} steps were done; the task may be partly finished."

        private fun pauseClock() {
            workingSince?.let { memory.workedMs += nowMs() - it }
            workingSince = null
        }

        private fun end(end: WorkerEnd): Nothing = throw Ended(end)

        // ---- The user --------------------------------------------------------------------------

        private suspend fun ask(request: PendingRequest): UserReply {
            pauseClock()
            try {
                val reply = host.ask(request)
                if (reply == UserReply.None) {
                    memory.mayHaveActed = false
                    end(WorkerEnd.Stopped("There was no answer, so the task was stopped. The step was not done."))
                }
                return reply
            } finally {
                workingSince = nowMs()
            }
        }

        private suspend fun approve(request: PendingRequest): Boolean {
            val key = listOf(request.prompt, request.app, request.target, request.text)
            if (key in memory.rejected) return false
            val approved = ask(request) == UserReply.Approved
            if (!approved) memory.rejected.add(key)
            return approved
        }

        private suspend fun question(text: String) {
            val question = text.trim().take(MAX_QUESTION_CHARS)
            if (ActionRisk.asksForSecret(question)) {
                handOver("This step needs a password or code. Please do it yourself, then tap “I did it”.")
                return
            }
            when (val reply = ask(PendingRequest(UUID.randomUUID().toString(), RequestKind.QUESTION, question))) {
                is UserReply.Answer -> memory.addAnswer(question, reply.text, reply.ownWords)
                else -> note("The user did not answer ${JsonPrimitive(question)}.")
            }
        }

        /** Nothing is seen or touched there. It goes on by itself when that screen is gone. */
        private suspend fun protectedScreen(seen: Seen) {
            // The notification panel, for example, is often open for a moment only.
            if (withTimeoutOrNull(PASSING_SCREEN_MS) { awaitUnprotected() } != null) return
            val name = screen.protectedBy() ?: "This screen"
            val prompt = "$name is open. DroidDive doesn’t look at it or tap there, because it can show private things. " +
                "Do what you need there, or close it. The task then goes on by itself."
            val request = PendingRequest(UUID.randomUUID().toString(), RequestKind.DO_IT_YOURSELF, prompt, seen.controls.app)
            val reply = coroutineScope {
                val watch = launch {
                    awaitUnprotected()
                    host.stepIsOver(request.id)
                }
                try {
                    ask(request)
                } finally {
                    watch.cancel()
                }
            }
            if (reply != UserReply.Approved) end(WorkerEnd.Stopped("The task was stopped because $name was open."))
            note("The user dealt with a protected screen.")
        }

        private suspend fun awaitUnprotected() {
            var clear = 0
            // Twice, because one protected screen may be followed by another.
            while (clear < 2) {
                delay(PROTECTED_POLL_MS)
                clear = if (screen.protectedBy() == null) clear + 1 else 0
            }
        }

        /** The user does this step; only the fact that it is done comes back. */
        private suspend fun handOver(prompt: String, app: String? = null) {
            val reply = ask(PendingRequest(UUID.randomUUID().toString(), RequestKind.DO_IT_YOURSELF, prompt, app))
            if (reply != UserReply.Approved) end(WorkerEnd.Stopped("The task was stopped because this step was not done."))
            note("The user did a step by hand and says it is done.")
        }

        // ---- Screen and texts ------------------------------------------------------------------

        private suspend fun observe(since: UiChangeMark?): Seen {
            timeLeft()
            // The facts anchor coordinate taps. After an action they are read last, because the
            // screen settles inside observe(); a change in that short gap goes unnoticed.
            val before = if (since == null) gate.look() else null
            val observation = screen.observe(since)
            return Seen(observation, Controls(observation.controls), before ?: gate.look())
        }

        private fun request(seen: Seen) = ModelRequest(
            sessionId = sessionId,
            system = WorkerPrompt.system(mode),
            tools = WorkerActions.specs(mode),
            userText = WorkerPrompt.user(memory, seen.observation, seen.controls, hasPicture = picture(seen) != null, MAX_STEPS - memory.steps, timeIsShort = timeLeft() < SHORT_TIME_MS),
            imageJpeg = picture(seen),
        )

        private fun picture(seen: Seen): ByteArray? = if (allowControlsOnly) null else seen.observation.jpeg

        private fun finish(action: WorkerAction.Finish, seen: Seen): WorkerEnd {
            val summary = action.summary.trim().take(MAX_SUMMARY_CHARS)
            if (!action.done) return WorkerEnd.Failed(summary)
            // Kept for the evals. The user is not told, because a missing quote says little about the result.
            return WorkerEnd.Completed(summary, verified = seen.controls.shows(action.evidence))
        }

        private fun note(line: String) {
            memory.log.add(line.replace('\n', ' '))
        }
    }

    private class Seen(val observation: WorkerObservation, val controls: Controls, val facts: ScreenFacts?) {
        val fingerprint: String =
            if (controls.items.isNotEmpty()) {
                controls.items.joinToString("\n") { it.line }
            } else {
                observation.jpeg?.contentHashCode().toString()
            }

        /** Like [fingerprint], but the same although small things on the screen changed. */
        val outline: String = if (controls.items.isNotEmpty()) controls.outline else fingerprint

        fun change(): String = when (observation.change) {
            UiChange.NO_CHANGE -> "no_change"
            UiChange.CHANGED -> "changed"
            UiChange.NEW_WINDOW -> "new_screen"
            UiChange.UNKNOWN -> "unknown whether the screen changed"
        }
    }

    /** One log line. Labels come from the screen and are quoted. Null [controls] keeps the ids. */
    private fun describe(action: PhoneAction, controls: Controls?): String {
        fun element(ref: PhoneAction.TapElement): String =
            controls?.get(ref.elementId)?.texts?.firstOrNull()?.let { JsonPrimitive(it).toString() }
                ?: if (controls == null) ref.elementId else "an unlabelled control"
        return when (action) {
            is PhoneAction.Tap -> "Tap at ${action.x},${action.y}"
            is PhoneAction.LongPress -> "Long press at ${action.x},${action.y}"
            is PhoneAction.TapElement -> "${if (action.longPress) "Long press on" else "Tap on"} ${element(action)}"
            is PhoneAction.TapText -> "Tap on ${JsonPrimitive(action.text)}"
            is PhoneAction.Swipe -> "Swipe ${action.x1},${action.y1} to ${action.x2},${action.y2}"
            is PhoneAction.Scroll -> "Scroll, finger ${action.direction}${action.x?.let { " at $it,${action.y}" }.orEmpty()}"
            is PhoneAction.Type -> {
                val mode = if (action.replace) "Replace" else "Add"
                val field = action.field?.let { " in ${element(it)}" }.orEmpty()
                "$mode text ${JsonPrimitive(action.text)}$field${if (action.submit) " and submit" else ""}"
            }
            is PhoneAction.PressKey -> "Press ${action.key}"
            is PhoneAction.OpenApp -> "Open app ${JsonPrimitive(action.query)}"
            is PhoneAction.OpenUrl -> "Open address ${JsonPrimitive(action.url)}"
        }
    }

    /** One action and the [outline] of its screen, without what may differ from round to round. */
    private data class Step(
        val action: String,
        val outline: String,
        val hasField: Boolean = false,
        /** Taps a text field or types into it. */
        val entersField: Boolean = false,
        val submits: Boolean = false,
        val leaves: Boolean = false,
    )

    private fun stepOf(action: PhoneAction, seen: Seen): Step {
        val what = when (action) {
            // The place counts, because the words there may change: "12 comments" is "13 comments" a moment later.
            is PhoneAction.TapElement -> {
                val item = seen.controls[action.elementId]
                val label = if (item?.editable == true) "field" else Controls.outline(item?.texts?.firstOrNull().orEmpty())
                "Tap $label at ${item?.center}, long ${action.longPress}"
            }
            is PhoneAction.Type -> "Type"
            else -> describe(action, seen.controls)
        }
        return Step(
            action = what,
            outline = seen.outline,
            hasField = seen.controls.items.any { it.editable },
            entersField = action is PhoneAction.Type || (action is PhoneAction.TapElement && seen.controls[action.elementId]?.editable == true),
            submits = (action is PhoneAction.Type && action.submit) || (action is PhoneAction.PressKey && action.key == "enter"),
            leaves = action is PhoneAction.OpenApp || (action is PhoneAction.PressKey && action.key in LEAVING_KEYS),
        )
    }

    /** For the HUD: fixed words only, because it is also visible in recordings. */
    private fun status(action: PhoneAction): String = when (action) {
        is PhoneAction.Tap, is PhoneAction.TapElement, is PhoneAction.TapText -> "Tapping"
        is PhoneAction.LongPress -> "Pressing and holding"
        is PhoneAction.Swipe -> "Swiping"
        is PhoneAction.Scroll -> "Scrolling"
        is PhoneAction.Type -> "Typing"
        is PhoneAction.PressKey -> "Pressing ${action.key}"
        is PhoneAction.OpenApp -> "Opening an app"
        is PhoneAction.OpenUrl -> "Opening a web page"
    }

    companion object {
        const val MAX_STEPS = 30
        const val MAX_WORK_MS = 180_000L
        const val MAX_WITHOUT_CHANGE = 3
        const val MAX_REPEATS = 3
        private const val MAX_ROUND = 6
        private val LEAVING_KEYS = setOf("back", "home", "recents")
        private const val MAX_INVALID = 3
        private const val RETRY_CAPTURE_MS = 1_000L
        private const val PASSING_SCREEN_MS = 3_000L
        private const val PROTECTED_POLL_MS = 500L
        private const val MAX_QUESTION_CHARS = 300
        private const val MAX_SUMMARY_CHARS = 1_600
        private const val SHORT_TIME_MS = 30_000L

        private const val MAX_READ_SCREENS = 60
        private const val MAX_READ_CHARS = 24_000
        private const val MAX_READ_MS = 90_000L

        /** Reading leaves this much for the answer: two slow model calls. */
        private const val ANSWER_TIME_MS = 45_000L

        /** Time for a slow connection to bring the next page before the list counts as finished. */
        private const val LOAD_MORE_MS = 6_000L
        private const val LOOK_AGAIN_MS = 1_000L
        private const val LIST_GONE = "The list is no longer in front."
    }
}
