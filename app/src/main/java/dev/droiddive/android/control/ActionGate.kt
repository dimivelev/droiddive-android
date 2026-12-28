package dev.droiddive.android.control

import dev.droiddive.android.control.SafetyPolicy.Decision
import dev.droiddive.android.data.AskFirst
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.RequestedAction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Under which conditions one action may run. */
class ActionPermit(
    /** Checked right before every effect. Must be cheap and must not take a lock. */
    val isCurrent: () -> Boolean,
    /** What the user typed for this action's task. With the gate's userText it decides whether the user named an address. */
    val typedText: () -> String,
    /** Shows the card and returns whether the user approved. */
    val confirm: suspend (PendingRequest) -> Boolean,
    /** The model asked for approval itself. It can only add a card, never remove one. */
    val needsConfirmation: Boolean = false,
    /** The screen the action was chosen on; coordinates are valid only while it is unchanged. */
    val observed: ScreenFacts? = null,
    /** The task may only look: nothing is ever sent. */
    val lookOnly: Boolean = false,
    /** Returns when an action may start; suspends for a short time while the user is speaking. */
    val awaitTurn: suspend () -> Unit = {},
)

enum class GateStatus {
    /** Handed to the controller; its result says how it went. */
    EXECUTED,

    /** Not sent: a rule forbids it, or the target is gone. */
    REFUSED,

    /** Not sent: the task was stopped or changed, or the screen changed. */
    STALE,

    /** Not sent: the user said no or did not answer. */
    REJECTED,

    /** Not sent: a secret is involved and the user has to do it. */
    DO_IT_YOURSELF,
}

class GateResult(val status: GateStatus, val result: ToolResult)

/**
 * The only way to act on the phone, for both models. Models propose; this class decides.
 *
 * As a [ScreenController] it serves the voice model's own tools. A task uses [perform]. While a
 * task is active the voice model can neither act nor read the screen.
 */
class ActionGate(
    private val controller: ScreenController,
    private val reader: ScreenReader,
    private val safety: SafetyPolicy,
    private val confirmDirect: suspend (PendingRequest) -> Boolean,
    /** The user's own words in the voice session, spoken or typed; never a model's. */
    private val userText: () -> String = { "" },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : ScreenController {
    private val handOffLock = HandOffLock()
    private val oneAtATime = Mutex()

    /** Set by the task coordinator. */
    @Volatile
    var isTaskActive: () -> Boolean = { false }

    /** Set by the task coordinator: a card of the task is waiting for the user. */
    @Volatile
    var isTaskCardOpen: () -> Boolean = { false }

    /** How long the request to the user needs to leave the screen after the answer. */
    @Volatile
    var cardRemovalMs: () -> Long = { CARD_REMOVAL_MS }
    private val openCards = AtomicInteger(0)

    /** The last action typed something. Some apps do not report what stands in their fields. */
    @Volatile
    private var justTyped = false

    /** The screen as it is now, to be passed back as [ActionPermit.observed]. */
    suspend fun look(): ScreenFacts? = reader.read()

    /** Call after withdrawing permits: on return no action with an old permit can still be sent. */
    fun awaitIdle() = handOffLock.awaitIdle()

    suspend fun perform(action: PhoneAction, permit: ActionPermit): GateResult {
        if (permit.lookOnly) return GateResult(GateStatus.REFUSED, failure("LOOK_ONLY", "This task may only look at the screen."))
        permit.awaitTurn()
        if (!permit.isCurrent()) return stale(NOT_CURRENT, MSG_NOT_CURRENT)
        val first = judge(action, permit)
        val approved = when (first) {
            is Verdict.No -> return first.result
            is Verdict.Go -> false
            is Verdict.Ask -> {
                openCards.incrementAndGet()
                val yes = try {
                    permit.confirm(first.request)
                } finally {
                    openCards.decrementAndGet()
                }
                if (!yes) {
                    return GateResult(GateStatus.REJECTED, failure("NOT_APPROVED", "The user did not approve this. It was not done."))
                }
                // Give the card time to disappear, so that it cannot take the tap.
                delay(cardRemovalMs())
                permit.awaitTurn()
                true
            }
        }
        if (!permit.isCurrent()) return stale(NOT_CURRENT, MSG_NOT_CURRENT)
        return oneAtATime.withLock {
            // The approval was for what the card showed. Anything else needs a new look.
            val target = if (!approved) {
                first.target
            } else {
                when (val again = judge(action, permit)) {
                    is Verdict.No -> return@withLock again.result
                    else -> if (again.target?.basis != first.target?.basis) return@withLock changed() else again.target
                }
            }
            execute(action, permit, target, approved)
        }
    }

    // ---- Judging -------------------------------------------------------------------------------

    /** What an approval or an observation was about. Equal values mean "still the same". */
    private data class Basis(
        val packageName: String?,
        val windowId: Int?,
        val title: String?,
        val size: Pair<Int, Int>,
        val control: ElementSignature.Identity?,
        val context: String?,
        /** Text the action would send or change. */
        val text: String?,
    )

    private class Target(
        val basis: Basis,
        val node: RawUiNode?,
        val label: String?,
        val isField: Boolean,
        val onKeyboard: Boolean = node?.window == WindowKind.KEYBOARD,
        val front: Front? = null,
    )

    /** What must still be in front at each effect; null while that does not matter. */
    private class Expected(@Volatile var front: Front?)

    private sealed interface Verdict {
        val target: Target?

        class Go(override val target: Target?) : Verdict

        class Ask(override val target: Target?, val request: PendingRequest) : Verdict

        class No(val result: GateResult) : Verdict {
            override val target: Target? = null
        }
    }

    private class Refusal(val result: GateResult) : Exception()

    private suspend fun judge(action: PhoneAction, permit: ActionPermit): Verdict =
        try {
            decide(action, permit)
        } catch (refusal: Refusal) {
            Verdict.No(refusal.result)
        }

    private suspend fun decide(action: PhoneAction, permit: ActionPermit): Verdict {
        when (action) {
            is PhoneAction.OpenApp -> return verdict(action, Decision.Allow, permit, null, target = action.query, text = null)
            is PhoneAction.OpenUrl ->
                return verdict(action, safety.checkUrl(action.url, ownWords(permit)), permit, null, target = action.url, text = null)
            else -> Unit
        }
        val facts = reader.read() ?: refuse("ACCESSIBILITY_OFF", AndroidScreenController.MSG_ACCESSIBILITY_DISABLED)
        // Deny rules come first, so that no card is shown for something that is forbidden anyway.
        val key = (action as? PhoneAction.PressKey)?.key?.trim()?.lowercase(Locale.ROOT)
        obey(if (key != null) safety.checkKey(facts.foreground, key) else safety.checkForeground(facts.foreground, name(action)))
        for ((x, y) in points(action)) {
            val under = ForegroundResolver.windowAt(facts.windows, facts.pixelX(x), facts.pixelY(y))
            obey(safety.checkAction(under?.packageName, name(action)))
            if (facts.hitsOwnPanel(facts.pixelX(x), facts.pixelY(y))) {
                refuse("OWN_OVERLAY", "DroidDive's own panel covers that place. Use an element id, or scroll the target away from it.")
            }
        }

        val target = resolve(action, facts)
        val systemKey = key != null && key !in ENTER_KEYS
        val usesFocus = key in ENTER_KEYS || (action is PhoneAction.Type && action.field == null)
        // The focus can also be in a panel of ours above another app.
        val ownFocus = usesFocus && facts.windows.any { it.packageName == reader.ownPackage && it.focused }
        if (!systemKey && (target.basis.packageName == reader.ownPackage || ownFocus)) {
            refuse("OWN_APP", "That is DroidDive itself. Open the app you need first.")
        }
        val seen = permit.observed
        if (seen != null && goesToFront(action) && !front(seen).isSame(front(facts))) throw Refusal(changed())
        if (seen != null && points(action).isNotEmpty()) {
            val then = try {
                resolve(action, seen).basis
            } catch (_: Refusal) {
                null
            }
            // Nearby text may tick on, such as a clock, without making the place another one.
            fun Basis.place() = copy(text = null, context = null)
            if (then?.place() != target.basis.place()) throw Refusal(changed())
        }
        return verdict(action, rule(action, facts, target, ownWords(permit)), permit, target, target.label, target.basis.text)
    }

    private fun rule(action: PhoneAction, facts: ScreenFacts, target: Target, userText: String): Decision {
        val node = target.node
        val app = target.basis.packageName
        return when (action) {
            is PhoneAction.Tap, is PhoneAction.LongPress, is PhoneAction.TapElement, is PhoneAction.TapText -> {
                if (target.onKeyboard && facts.passwordFocused) return PASSWORD
                // For a key it matters which app receives it, not which keyboard draws it.
                val receiver = if (target.onKeyboard) facts.foreground.appPackage else app
                val subject = node?.let { subject(it, target) }
                val decision = safety.checkTap(subject, receiver, written(facts))
                if (decision !is Decision.Allow) return decision
                val field = focusedField(facts.snapshot)?.let { facts.snapshot.raw[it] }
                val address = safety.checkSubmittedText(field?.typedText(), field?.viewId, userText)
                if (address is Decision.Allow || !ActionRisk.mayOpenAddress(subject, field?.text.orEmpty())) Decision.Allow else address
            }
            is PhoneAction.Swipe ->
                // "Slide to pay" is a button too; a swipe over a list row is not.
                if (node == null) Decision.Allow else safety.checkTap(subject(node, target).copy(context = null), null, written(facts))
            is PhoneAction.Type -> {
                if (action.field == null && facts.passwordFocused) return PASSWORD
                val hint = node?.takeIf { it.showsHint || it.text.isNullOrBlank() }?.ownLabel
                val secret = safety.checkSecretField(hint ?: node?.description, node?.viewId, node?.password == true)
                when {
                    secret !is Decision.Allow -> secret
                    action.submit -> enter(app, target.basis.text, node, userText)
                    else -> Decision.Allow
                }
            }
            is PhoneAction.PressKey ->
                when {
                    action.key.trim().lowercase(Locale.ROOT) !in ENTER_KEYS -> Decision.Allow
                    facts.passwordFocused -> PASSWORD
                    else -> enter(app, node?.typedText(), node, userText)
                }
            else -> Decision.Allow
        }
    }

    private fun written(facts: ScreenFacts): Boolean = justTyped || drafts(facts.snapshot) != null

    private fun enter(app: String?, fieldText: String?, field: RawUiNode?, userText: String): Decision {
        val decision = safety.checkEnter(app)
        return if (decision is Decision.Allow) safety.checkSubmittedText(fieldText, field?.viewId, userText) else decision
    }

    private fun RawUiNode.typedText(): String? = text?.takeIf { !showsHint && !password }

    private fun subject(node: RawUiNode, target: Target) = TapSubject(
        label = target.label,
        className = node.className,
        viewId = node.viewId,
        editable = node.editable,
        keyboard = node.window == WindowKind.KEYBOARD,
        context = target.basis.context,
    )

    private fun verdict(
        action: PhoneAction,
        decision: Decision,
        permit: ActionPermit,
        about: Target?,
        target: String?,
        text: String?,
    ): Verdict {
        val reason = when (decision) {
            is Decision.Confirm -> if (safety.ask == AskFirst.NEVER) return Verdict.Go(about) else decision.reason
            is Decision.Allow -> if (permit.needsConfirmation && mayAsk(action, target)) "DroidDive wants your approval for this step." else return Verdict.Go(about)
            else -> {
                obey(decision)
                return Verdict.Go(about)
            }
        }
        val request = PendingRequest(
            id = UUID.randomUUID().toString(),
            kind = RequestKind.CONFIRMATION,
            prompt = reason,
            app = about?.basis?.packageName?.let(reader::appName),
            target = UiTree.capLabel(target, MAX_CARD_CHARS).ifBlank { PendingRequest.NO_LABEL },
            text = text?.let { UiTree.capLabel(it, MAX_CARD_CHARS) }?.ifBlank { null },
            action = requested(action),
        )
        return Verdict.Ask(about, request)
    }

    /** Whether the model's own wish for a question counts. */
    private fun mayAsk(action: PhoneAction, target: String?): Boolean = when (safety.ask) {
        AskFirst.NEVER -> false
        AskFirst.ALWAYS -> true
        AskFirst.IMPORTANT -> when (action) {
            is PhoneAction.OpenApp, is PhoneAction.Scroll -> false
            is PhoneAction.PressKey -> action.key.trim().lowercase(Locale.ROOT) in ENTER_KEYS
            is PhoneAction.Type -> action.submit
            is PhoneAction.Tap, is PhoneAction.TapElement, is PhoneAction.TapText -> !ActionRisk.isLooking(target)
            else -> true
        }
    }

    private fun obey(decision: Decision) {
        when (decision) {
            is Decision.Deny -> refuse("DENIED", decision.reason)
            is Decision.DoItYourself ->
                throw Refusal(GateResult(GateStatus.DO_IT_YOURSELF, failure("DO_IT_YOURSELF", decision.reason)))
            is Decision.Allow, is Decision.Confirm -> Unit
        }
    }

    // ---- Finding the target --------------------------------------------------------------------

    private fun resolve(action: PhoneAction, facts: ScreenFacts): Target {
        val ui = facts.snapshot
        return when (action) {
            is PhoneAction.Tap -> at(facts, action.x, action.y, longPress = false)
            is PhoneAction.LongPress -> at(facts, action.x, action.y, longPress = true)
            is PhoneAction.TapElement -> target(facts, find(action, ui))
            is PhoneAction.TapText -> {
                val matches = ui.raw.indices.filter { index ->
                    val node = ui.raw[index]
                    node.window != WindowKind.KEYBOARD && !node.password &&
                        (UiTree.matches(node.text, action.text, action.exact) || UiTree.matches(node.description, action.text, action.exact))
                }
                val index = matches.getOrNull(action.index.coerceAtLeast(0))
                    ?: refuse("NOT_FOUND", "No element with text \"${action.text}\" was found.")
                target(facts, index)
            }
            is PhoneAction.Swipe -> at(facts, action.x1, action.y1, longPress = false)
            is PhoneAction.Scroll -> screen(facts, facts.foreground.appPackage, activeWindow(facts), null)
            is PhoneAction.Type -> {
                val index = action.field?.let { find(it, ui) } ?: focusedField(ui)
                val node = index?.let { ui.raw[it] }
                if (action.field != null && node?.editable != true) refuse("NOT_A_FIELD", "That element is not a text field.")
                val existing = if (action.replace || node == null || node.showsHint) "" else node.text.orEmpty()
                target(facts, index, text = existing + action.text, isField = true)
            }
            is PhoneAction.PressKey -> target(facts, focusedField(ui), isField = true)
            is PhoneAction.OpenApp, is PhoneAction.OpenUrl -> error("has no target")
        }
    }

    private fun find(ref: PhoneAction.TapElement, ui: UiSnapshot): Int {
        val signature = reader.signature(ref.observationId, ref.elementId)
            ?: refuse("STALE_OBSERVATION", "Element \"${ref.elementId}\" is unknown or too old. Look again.")
        return when (val match = ElementMatcher.find(signature, ui)) {
            is ElementMatch.Found -> match.index
            ElementMatch.Gone -> refuse("ELEMENT_GONE", "That element is no longer on screen. Look again.")
            ElementMatch.Ambiguous -> refuse("ELEMENT_AMBIGUOUS", "Several elements now look like that one. Look again.")
        }
    }

    /** The control the controller would snap to, chosen by the same rules. */
    private fun at(facts: ScreenFacts, x: Int, y: Int, longPress: Boolean): Target {
        val px = facts.pixelX(x)
        val py = facts.pixelY(y)
        val window = ForegroundResolver.windowAt(facts.windows, px, py)
        val limit = facts.geometry.widthPx.toLong() * facts.geometry.heightPx * TapSnapper.MAX_AREA_FRACTION
        val nodes = facts.snapshot.raw.withIndex()
            .filter { (_, node) -> node.hasArea && (window == null || node.windowId == window.id) }
            .filter { (_, node) -> (node.right - node.left).toLong() * (node.bottom - node.top) <= limit }
            .map { (index, node) ->
                SnapNode(
                    left = node.left, top = node.top, right = node.right, bottom = node.bottom,
                    clickable = node.clickable, longClickable = node.longClickable, editable = node.editable,
                    checkable = node.checkable, enabled = node.enabled, index = index,
                )
            }
        val chosen = TapSnapper.chooseTarget(px, py, nodes, facts.tapTolerancePx, longPress)
        if (chosen != null) return target(facts, chosen.node.index)
        return screen(
            facts,
            window?.packageName ?: facts.foreground.appPackage,
            window?.id,
            null,
            onKeyboard = window?.kind == WindowKind.KEYBOARD,
        )
    }

    private fun target(facts: ScreenFacts, index: Int?, text: String? = null, isField: Boolean = false): Target {
        val ui = facts.snapshot
        if (index == null) return screen(facts, facts.foreground.appPackage, activeWindow(facts), text, isField)
        val node = ui.raw[index]
        val basis = Basis(
            packageName = node.packageName,
            windowId = node.windowId,
            title = ui.title(node.windowId),
            size = facts.geometry.widthPx to facts.geometry.heightPx,
            // The content of a field changes while its identity does not.
            control = ui.identity(index).let { if (node.editable) it.copy(label = null) else it },
            context = ui.context(index),
            text = text ?: drafts(ui),
        )
        return Target(basis, node, if (node.editable && node.password) null else ui.label(index), isField, front = front(facts))
    }

    private fun screen(
        facts: ScreenFacts,
        app: String?,
        windowId: Int?,
        text: String?,
        isField: Boolean = false,
        onKeyboard: Boolean = false,
    ): Target {
        val basis = Basis(
            packageName = app,
            windowId = windowId,
            title = windowId?.let(facts.snapshot::title),
            size = facts.geometry.widthPx to facts.geometry.heightPx,
            control = null,
            context = null,
            text = text ?: drafts(facts.snapshot),
        )
        return Target(basis, null, null, isField, onKeyboard)
    }

    /** What the user would send: the text now standing in the fields on screen. */
    private fun drafts(ui: UiSnapshot): String? =
        ui.raw.filter { it.editable && !it.password && !it.showsHint && it.window != WindowKind.KEYBOARD }
            .mapNotNull { it.text?.trim()?.ifEmpty { null } }
            .joinToString("\n")
            .ifEmpty { null }

    private fun focusedField(ui: UiSnapshot): Int? = ui.raw.indexOfFirst { it.focused && it.editable }.takeIf { it >= 0 }

    private fun activeWindow(facts: ScreenFacts): Int? =
        ForegroundResolver.topApp(facts.windows)?.id

    /** True for actions without a target of their own: whatever is in front receives them. */
    private fun goesToFront(action: PhoneAction): Boolean = when (action) {
        is PhoneAction.Type -> action.field == null
        is PhoneAction.Scroll -> true
        is PhoneAction.PressKey -> action.key.trim().lowercase(Locale.ROOT).let { it == "back" || it in ENTER_KEYS }
        else -> false
    }

    private fun front(facts: ScreenFacts): Front = ForegroundResolver.front(facts.windows, facts.foreground, reader.ownPackage)

    private fun points(action: PhoneAction): List<Pair<Int, Int>> = when (action) {
        is PhoneAction.Tap -> listOf(action.x to action.y)
        is PhoneAction.LongPress -> listOf(action.x to action.y)
        is PhoneAction.Swipe -> listOf(action.x1 to action.y1, action.x2 to action.y2)
        else -> emptyList()
    }

    private fun ScreenFacts.hitsOwnPanel(x: Int, y: Int): Boolean =
        ForegroundResolver.ownPanelAt(windows, reader.ownPackage, x, y, geometry.widthPx, geometry.heightPx)

    private fun ScreenFacts.pixelX(x: Int): Int = (x.coerceIn(0, 1000) * geometry.widthPx / 1000).coerceAtMost(geometry.widthPx - 1)

    private fun ScreenFacts.pixelY(y: Int): Int = (y.coerceIn(0, 1000) * geometry.heightPx / 1000).coerceAtMost(geometry.heightPx - 1)

    // ---- Acting --------------------------------------------------------------------------------

    private suspend fun execute(action: PhoneAction, permit: ActionPermit, target: Target?, approved: Boolean): GateResult {
        val expected = Expected(permit.observed?.takeIf { goesToFront(action) }?.let(::front))
        val handOff = HandOff(
            lock = handOffLock,
            check = {
                if (!permit.isCurrent()) throw StaleActionException(NOT_CURRENT, MSG_NOT_CURRENT)
                // Whoever acts now could press the card and approve something itself.
                if (openCards.get() > 0 || isTaskCardOpen()) throw StaleActionException("CARD_OPEN", MSG_CARD_OPEN)
            },
            checkTarget = { touched -> if (!stillAllowed(touched, target, approved)) throw StaleActionException(CHANGED, MSG_CHANGED) },
            checkScreen = {
                expected.front?.let { if (reader.front()?.isSame(it) != true) throw StaleActionException(CHANGED, MSG_CHANGED) }
            },
        )
        return try {
            val result = withContext(handOff) { run(action, target, expected) }
            if (action !is PhoneAction.Swipe && action !is PhoneAction.Scroll) justTyped = action is PhoneAction.Type && !action.submit
            GateResult(GateStatus.EXECUTED, result)
        } catch (withdrawn: StaleActionException) {
            currentCoroutineContext().ensureActive()
            if (!handOff.used) return stale(withdrawn.code, withdrawn.message.orEmpty())
            // An early part, such as the text before Enter, had already been sent.
            val partly = failure(withdrawn.code, "${withdrawn.message} An earlier part of it was already done.", mayHaveRun = true)
            GateResult(GateStatus.EXECUTED, partly)
        }
    }

    /** The user's own words, the only place where an address counts as named by the user. */
    private fun ownWords(permit: ActionPermit): String = userText() + "\n" + permit.typedText()

    /** Compares the control found at the last moment with the one that was judged. */
    private fun stillAllowed(touched: TouchTarget, target: Target?, approved: Boolean): Boolean {
        val node = target?.node
        val sameKind = node != null && node.viewId == touched.viewId && node.className == touched.className
        if (target?.isField == true) return node == null || sameKind
        val label = touched.label.orEmpty()
        if (sameKind && (label == target.label.orEmpty() || label == UiTree.capLabel(node.ownLabel))) return true
        if (approved) return false
        // Without a question, only what carries the same risk as the control that was judged.
        val risk = safety.tapRisk(TapSubject(touched.label, touched.className, touched.viewId)) ?: return true
        return node != null && risk == safety.tapRisk(subject(node, target))
    }

    private suspend fun run(action: PhoneAction, target: Target?, expected: Expected): ToolResult = when (action) {
        is PhoneAction.Tap -> controller.tap(action.x, action.y)
        is PhoneAction.LongPress -> controller.longPress(action.x, action.y, action.durationMs)
        is PhoneAction.TapElement -> controller.tapElement(action.observationId, action.elementId, action.longPress)
        is PhoneAction.TapText -> controller.tapText(action.text, action.exact, action.index)
        is PhoneAction.Swipe -> controller.swipe(action.x1, action.y1, action.x2, action.y2, action.durationMs)
        is PhoneAction.Scroll -> controller.scroll(action.direction, action.distance, action.x, action.y)
        is PhoneAction.Type -> type(action, target, expected)
        is PhoneAction.PressKey -> controller.pressKey(action.key)
        is PhoneAction.OpenApp -> controller.openApp(action.query)
        is PhoneAction.OpenUrl -> controller.openUrl(action.url)
    }

    private suspend fun type(action: PhoneAction.Type, target: Target?, expected: Expected): ToolResult {
        val field = action.field
        val wanted = target?.node
        if (field != null) expected.front = target?.front
        if (field != null && wanted != null && !wanted.focused) {
            // In split screen this tap may bring the field's own window to the front.
            expected.front = null
            val tapped = controller.tapElement(field.observationId, field.elementId)
            if (!tapped.ok) return tapped
            val focused = withTimeoutOrNull(FOCUS_WAIT_MS) {
                while (true) {
                    val facts = reader.read()
                    val ui = facts?.snapshot
                    val now = ui?.let(::focusedField)?.let { ui.raw[it] }
                    expected.front = facts?.let(::front)
                    if (now != null && now.windowId == wanted.windowId && now.viewId == wanted.viewId && now.className == wanted.className) break
                    delay(FOCUS_POLL_MS)
                }
                true
            }
            if (focused != true) {
                return failure("FIELD_NOT_FOCUSED", "The field was tapped but did not take the focus. Nothing was typed. Look again.", mayHaveRun = true)
            }
        }
        return controller.typeText(action.text, action.submit, action.replace)
    }

    // ---- The voice model's own tools -----------------------------------------------------------

    private suspend fun direct(action: PhoneAction): ToolResult {
        if (isTaskActive()) return taskActive()
        val permit = ActionPermit(
            isCurrent = { !isTaskActive() },
            typedText = { "" },
            confirm = { request ->
                val shown = request.copy(answerByMs = nowMs() + CARD_TIMEOUT_MS)
                withTimeoutOrNull(CARD_TIMEOUT_MS) { confirmDirect(shown) } ?: false
            },
        )
        return perform(action, permit).result
    }

    /** Reads for the voice model; the result is dropped if a task started meanwhile. */
    private suspend fun unlessTask(block: suspend () -> ToolResult): ToolResult {
        if (isTaskActive()) return taskActive()
        val result = block()
        return if (isTaskActive()) taskActive() else result
    }

    override fun screenGeometry(): ScreenController.ScreenGeometry = controller.screenGeometry()

    override suspend fun tap(x: Int, y: Int): ToolResult = direct(PhoneAction.Tap(x, y))

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ToolResult = direct(PhoneAction.LongPress(x, y, durationMs))

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ToolResult =
        direct(PhoneAction.Swipe(x1, y1, x2, y2, durationMs))

    override suspend fun scroll(direction: String, distance: Int, x: Int?, y: Int?): ToolResult =
        direct(PhoneAction.Scroll(direction, distance, x, y))

    override suspend fun typeText(text: String, submit: Boolean, clearExisting: Boolean): ToolResult =
        direct(PhoneAction.Type(text, submit, clearExisting))

    override suspend fun pressKey(key: String): ToolResult = direct(PhoneAction.PressKey(key))

    override suspend fun openApp(query: String): ToolResult = direct(PhoneAction.OpenApp(query))

    override suspend fun openUrl(url: String): ToolResult = direct(PhoneAction.OpenUrl(url))

    override suspend fun tapText(text: String, exact: Boolean, index: Int): ToolResult = direct(PhoneAction.TapText(text, exact, index))

    override suspend fun tapElement(observationId: String, elementId: String, longPress: Boolean): ToolResult =
        direct(PhoneAction.TapElement(observationId, elementId, longPress))

    override suspend fun waitMillis(ms: Long): ToolResult = unlessTask { controller.waitMillis(ms) }

    override suspend fun getUiTree(maxElements: Int, interactiveOnly: Boolean): ToolResult =
        unlessTask { controller.getUiTree(maxElements, interactiveOnly) }

    override suspend fun drawAnnotation(
        kind: String,
        x: Int,
        y: Int,
        x2: Int?,
        y2: Int?,
        w: Int?,
        h: Int?,
        label: String?,
    ): ToolResult = unlessTask { controller.drawAnnotation(kind, x, y, x2, y2, w, h, label) }

    override suspend fun clearAnnotations(): ToolResult = controller.clearAnnotations()

    // ---- Results -------------------------------------------------------------------------------

    private fun refuse(code: String, message: String): Nothing = throw Refusal(GateResult(GateStatus.REFUSED, failure(code, message)))

    private fun changed() = stale(CHANGED, MSG_CHANGED)

    private fun stale(code: String, message: String) = GateResult(GateStatus.STALE, failure(code, message))

    private fun taskActive() = failure("TASK_ACTIVE", "A task is using the phone. Wait until it ends, or ask the user to stop it.")

    private fun failure(code: String, message: String, mayHaveRun: Boolean = false): ToolResult {
        val data = buildJsonObject { put("error_code", code) }
        return ToolResult.failure(message, if (mayHaveRun) JsonObject(data + ("may_have_executed" to JsonPrimitive(true))) else data)
    }

    /** What the card says the app will do. */
    private fun requested(action: PhoneAction): RequestedAction = when (action) {
        is PhoneAction.Tap, is PhoneAction.TapText -> RequestedAction.TAP
        is PhoneAction.TapElement -> if (action.longPress) RequestedAction.LONG_PRESS else RequestedAction.TAP
        is PhoneAction.LongPress -> RequestedAction.LONG_PRESS
        is PhoneAction.Swipe -> RequestedAction.SWIPE
        is PhoneAction.Scroll -> RequestedAction.SCROLL
        is PhoneAction.Type -> if (action.submit) RequestedAction.TYPE_AND_ENTER else RequestedAction.TYPE
        is PhoneAction.PressKey ->
            when (action.key.trim().lowercase(Locale.ROOT)) {
                in ENTER_KEYS -> RequestedAction.PRESS_ENTER
                "back" -> RequestedAction.PRESS_BACK
                "home" -> RequestedAction.PRESS_HOME
                else -> RequestedAction.PRESS_KEY
            }
        is PhoneAction.OpenApp -> RequestedAction.OPEN_APP
        is PhoneAction.OpenUrl -> RequestedAction.OPEN_LINK
    }

    /** Action names as [SafetyPolicy] puts them in its messages. */
    private fun name(action: PhoneAction): String = when (action) {
        is PhoneAction.Tap, is PhoneAction.TapElement -> "tap"
        is PhoneAction.LongPress -> "longPress"
        is PhoneAction.TapText -> "tapText"
        is PhoneAction.Swipe -> "swipe"
        is PhoneAction.Scroll -> "scroll"
        is PhoneAction.Type -> "typeText"
        is PhoneAction.PressKey -> "pressKey"
        is PhoneAction.OpenApp -> "openApp"
        is PhoneAction.OpenUrl -> "openUrl"
    }

    companion object {
        const val CARD_TIMEOUT_MS = 60_000L
        const val CARD_REMOVAL_MS = 250L

        /** On a slow phone the first start of the keyboard alone can take more than a second. */
        private const val FOCUS_WAIT_MS = 3_000L
        private const val FOCUS_POLL_MS = 100L
        private const val MAX_CARD_CHARS = 500
        private const val NOT_CURRENT = "NOT_CURRENT"
        private const val CHANGED = "SCREEN_CHANGED"
        private const val MSG_NOT_CURRENT = "This action is no longer wanted."
        private const val MSG_CARD_OPEN = "A question to the user is open. Wait for the answer."
        private const val MSG_CHANGED = "The screen changed. Look again before acting."
        private val ENTER_KEYS = setOf("enter", "ime_enter")
        private val PASSWORD = Decision.DoItYourself("A password field has the focus. Please fill it in yourself.")
    }
}
