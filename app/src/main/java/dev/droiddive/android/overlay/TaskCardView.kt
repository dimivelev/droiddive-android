package dev.droiddive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.TaskCoordinator
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.ui.design.DiveMotion
import dev.droiddive.android.ui.design.DiveType
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal
import dev.droiddive.android.ui.design.SpringCurve
import dev.droiddive.android.ui.design.SpringInterpolator
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The task stone: what the task does and "Stop task", and below that a card when the task or the voice model
 * needs the user. Main thread only.
 */
internal class TaskCardView(
    context: Context,
    private val callbacks: OverlayController.Callbacks,
) : LinearLayout(context) {
    private val guard = CardPressGuard(SystemClock::uptimeMillis)
    private val continueGuard = CardPressGuard(SystemClock::uptimeMillis)
    private val largeText = resources.configuration.fontScale >= LARGE_TEXT
    private var hiddenTaskId: String? = null
    private var lastState: AgentUiState? = null
    private val hideResult = Runnable(::hideTask)

    /** What the body shows now. */
    private var body: Body? = null

    /** The answer that was pressed last; the next color floods from it. */
    private var pressed: View? = null
    private var button: TaskButton? = null

    /** The color of the stone changes in this call. */
    private var flooding = false

    private val mark = SignalMarkView(context, Signal.STARTING)
    private val word = BarWordView(context, DiveType.StateWord)
    private val line =
        BarWordView(context, DiveType.Small).apply {
            maxLines = LINE_ROWS
            ellipsize = TextUtils.TruncateAt.END
        }
    private val words =
        LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dpInt(7f), dpInt(4f), dpInt(7f), dpInt(4f))
            addView(word)
            addView(line)
        }
    private val mainButton =
        StonePillButton(context, PillKind.STOP_TASK).apply {
            visibility = GONE
            setOnClickListener {
                when (button) {
                    // Works at once and always: stopping must never wait for anything.
                    TaskButton.STOP_TASK -> callbacks.onStopTask()
                    TaskButton.CLOSE -> hideTask()
                    null -> Unit
                }
            }
        }
    private val head = BarRow(mark, words, word, mainButton)

    private val details = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = LimitedScrollView(context).apply { addView(details) }
    private val timeBar = TimeBar(context)
    private val timeLine = stoneText(context, DiveType.Small, StoneColor.Ink)
    private val time =
        LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dpInt(8f), 0, dpInt(8f), dpInt(12f))
            addView(timeBar, LayoutParams(LayoutParams.MATCH_PARENT, dpInt(10f)))
            addView(timeLine, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dpInt(5f) })
        }
    private val answers = LinearLayout(context)

    /** The answers are measured in full before the time, and the time before the details. */
    private val footer =
        LinearLayout(context).apply {
            orientation = VERTICAL
            addView(time, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
            addView(answers, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    private val bodyBox =
        LinearLayout(context).apply {
            setPadding(dpInt(14f), 0, dpInt(14f), dpInt(14f))
            addView(scroll)
            addView(footer)
            visibility = GONE
        }

    /** The stone itself. It fills this view. */
    val stone =
        StoneLayout(context, Ground.BLUE).apply {
            signalView = mark
            wordsView = words
            onContentColor = ::setContentColor
            addView(head, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            // The weight only takes height away when there is too little.
            addView(bodyBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
        }

    /** Where drawings of the task start. */
    val signalView: View get() = mark

    /** True while a card waits for the user. */
    var needsAnswer = false
        private set

    /** True while there is a task or a request to show. */
    var wantsShown = false
        private set

    /**
     * Called after [needsAnswer] or [wantsShown] changed. Whoever sets it also shows and hides this view; the old
     * content stays drawn, so that it can leave with a movement.
     */
    var onShownChanged: (() -> Unit)? = null

    private var wide: Boolean? = null
    private var answerByMs: Long? = null
    private var silence = ""
    private val tick = Runnable(::showTime)

    /** How much this card gives way so that its facts can be seen: one of the ROOM values. */
    private var room = ROOM_ENOUGH
    private var least: Pair<Int, Int>? = null
    private var panel: LinearLayout? = null

    /** The value of the fact that can be long. */
    private var textValue: TextView? = null

    /** The card was made since the last layout, and [floodedCard] tells whether the color changed with it. */
    private var fresh = false
    private var floodedCard = false
    private val scrolledTime = stoneText(context, DiveType.Small, StoneColor.Ink)

    init {
        orientation = VERTICAL
        addView(stone, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        word.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        arrange(wide = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Hides these views from services that are not accessibility tools, like this app's own.
            // Screen readers still see them.
            setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
        visibility = GONE
    }

    /** The app's own accessibility service must not be able to answer or to stop. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        CardPressGuard.isInjected(event.flags, event.deviceId) || super.dispatchTouchEvent(event)

    private fun hideTask() {
        hiddenTaskId = lastState?.task?.taskId
        lastState?.let(::render)
    }

    fun render(state: AgentUiState) {
        lastState = state
        val task = state.task?.takeIf { it.taskId != hiddenTaskId }
        removeCallbacks(hideResult)
        if (task != null && !task.isActive()) postDelayed(hideResult, RESULT_VISIBLE_MS)

        val request = state.task?.takeIf { it.isActive() }?.pending ?: state.directRequest
        val card = request?.let(TaskCard::of)
        val look = taskLook(state.copy(task = task))
        guard.onShown(card?.requestId)
        val pausedId = task?.takeIf { it.phase == TaskPhase.PAUSED }?.taskId
        continueGuard.onShown(pausedId)

        val changed = needsAnswer != (card != null) || wantsShown != (look != null)
        needsAnswer = card != null
        wantsShown = look != null
        answerByMs = request?.answerByMs
        if (look != null) show(look, card, pausedId)
        updateTime()
        val listener = onShownChanged
        if (listener == null) {
            visibility = if (wantsShown) VISIBLE else GONE
        } else if (changed) {
            listener()
        }
    }

    private fun show(look: TaskLook, card: TaskCard?, pausedId: String?) {
        // The color first: it may start from a button that the new body no longer has.
        if (look.signal.ground != stone.ground) {
            stone.setGround(look.signal.ground, pressed)
            pressed = null
            flooding = true
        }
        mark.to(look.signal)
        val next =
            when {
                card != null -> Body.Request(card)
                pausedId != null -> Body.Paused(pausedId)
                // A result can be long, and for a question about the screen it is the answer.
                look.button == TaskButton.CLOSE && (largeText || look.line.length > LONG_LINE) -> Body.Result(look.line)
                else -> null
            }
        word.say(look.word)
        line.say(look.line)
        line.visibility = if (next is Body.Result || (largeText && card != null)) GONE else VISIBLE
        // With large text the button would stand between the state and its explanation.
        showButton(look.button.takeUnless { largeText && next is Body.Result })
        if (next != body) fill(next)
        flooding = false
    }

    private fun showButton(next: TaskButton?) {
        if (next == button) return
        button = next
        mainButton.visibility = if (next == null) GONE else VISIBLE
        if (next == null) return
        mainButton.text = next.label
        mainButton.kind = if (next == TaskButton.STOP_TASK) PillKind.STOP_TASK else PillKind.WHITE
    }

    // ---- Body ----------------------------------------------------------------------------------

    private sealed interface Body {
        data class Request(val card: TaskCard) : Body

        data class Paused(val taskId: String) : Body

        data class Result(val text: String) : Body
    }

    private fun fill(next: Body?) {
        body = next
        pressed = null
        room = ROOM_ENOUGH
        least = null
        panel = null
        textValue = null
        fresh = true
        floodedCard = flooding
        time.visibility = if (next is Body.Request) VISIBLE else GONE
        details.removeAllViews()
        answers.removeAllViews()
        scroll.scrollTo(0, 0)
        when (next) {
            is Body.Request -> fillCard(next.card)
            is Body.Paused ->
                addAnswer("Continue task", PillKind.main(stone.ground)) { view ->
                    if (accept(view, continueGuard.accepts(next.taskId))) callbacks.onContinueTask()
                }
            is Body.Result -> {
                addDetail(stoneText(context, DiveType.Body, stone.ground.ints.content).apply { text = next.text })
                if (largeText) addClose()
            }
            null -> Unit
        }
        scroll.visibility = if (details.childCount > 0) VISIBLE else GONE
        footer.visibility = if (answers.childCount > 0) VISIBLE else GONE
        placeBody()
        bodyBox.visibility = if (next == null) GONE else VISIBLE
        arrive()
    }

    private fun fillCard(card: TaskCard) {
        silence = card.silence
        fillDetails(card)
        for (action in card.actions) {
            addAnswer(card.label(action), if (action == CardAction.REJECT) PillKind.WHITE else PillKind.INK) { view ->
                if (accept(view, guard.accepts(card.requestId))) callbacks.onCardAction(card.requestId, action)
            }
        }
        // The state word alone does not say what the question is.
        @Suppress("DEPRECATION")
        post { if (body == Body.Request(card)) announceForAccessibility(listOfNotNull(card.source, card.title).joinToString(" ")) }
    }

    private fun addClose() {
        val close =
            StonePillButton(context, PillKind.WHITE).apply {
                text = TaskButton.CLOSE.label
                setOnClickListener { hideTask() }
            }
        answers.addView(close, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    /** The question, the facts and the sentence. Everything that is said here can scroll; the answers cannot. */
    private fun fillDetails(card: TaskCard) {
        details.removeAllViews()
        val content = stone.ground.ints.content
        val tight = room >= ROOM_TIGHT
        val approval = CardAction.APPROVE in card.actions
        val title = stoneText(context, if (tight) DiveType.Label else DiveType.Question, content).apply { text = card.title }
        // The facts repeat the question of an approval. A question of the AI is said nowhere else.
        if (tight && approval) {
            title.maxLines = 1
            title.ellipsize = TextUtils.TruncateAt.END
        }
        card.source?.let { source -> addDetail(stoneText(context, DiveType.Small, content).apply { text = source }) }
        if (room < ROOM_FACTS_FIRST) addDetail(title)
        if (card.facts.isNotEmpty()) addDetail(factPanel(card.facts).also { panel = it }, sides = 0f)
        if (room >= ROOM_FACTS_FIRST) addDetail(title)
        if (card.explanation.isNotEmpty()) addDetail(stoneText(context, DiveType.Small, content).apply { text = card.explanation })
        addDetail(scrolledTime)
        scrolledTime.visibility = if (room >= ROOM_TIME_SCROLLS) VISIBLE else GONE
        timeLine.visibility = if (room >= ROOM_TIME_SCROLLS) GONE else VISIBLE
        placeBody()
    }

    /** Sizes and gaps of the body for the [room] there is and for its shape. */
    private fun placeBody() {
        val tight = room >= ROOM_TIGHT
        val gap = dpInt(if (tight) 8f else 12f)
        val side = dpInt(if (tight) 10f else 14f)
        bodyBox.setPadding(side, 0, side, side)
        footer.setPadding(0, if (wide == true || details.childCount == 0) 0 else gap, 0, 0)
        time.setPadding(dpInt(8f), 0, dpInt(8f), if (room >= ROOM_TIME_SCROLLS && answerByMs == null) 0 else gap)
        // Two answers beside each other would break their words where the column is narrow and the text large.
        val stacked = tight && wide == true && largeText
        footer.layoutParams =
            if (wide == true) {
                LayoutParams(0, LayoutParams.WRAP_CONTENT, if (stacked) STACKED_SHARE else ANSWERS_SHARE).apply { marginStart = dpInt(12f) }
            } else {
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
        answers.orientation = if (stacked) VERTICAL else HORIZONTAL
        if (body !is Body.Request) return
        for (i in 0 until answers.childCount) {
            val answer = answers.getChildAt(i) as StonePillButton
            answer.setStyle(if (tight) DiveType.ButtonBar else DiveType.Button)
            answer.minimumHeight = dpInt(if (tight) 56f else 70f)
            val inside = dpInt(if (tight) 4f else 8f)
            answer.setPadding(dpInt(8f), inside, dpInt(8f), inside)
            answer.layoutParams =
                if (stacked) {
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = gap }
                } else {
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dpInt(12f) }
                }
        }
    }

    private fun addDetail(view: View, sides: Float = 8f) {
        details.addView(
            view,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(dpInt(sides), if (details.childCount == 0) 0 else dpInt(if (room >= ROOM_TIGHT) 8f else 12f), dpInt(sides), 0)
            },
        )
    }

    private fun addAnswer(label: String, kind: PillKind, onPress: (View) -> Unit) {
        val answer =
            StonePillButton(context, kind, DiveType.Button, minHeightDp = 70f).apply {
                text = label
                setPadding(dpInt(8f), dpInt(8f), dpInt(8f), dpInt(8f))
                setOnClickListener(onPress)
                arm()
            }
        answers.addView(
            answer,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { if (answers.childCount > 0) marginStart = dpInt(12f) },
        )
    }

    /** A press that comes too early moves the button a little and does nothing else. */
    private fun accept(view: View, waited: Boolean): Boolean {
        val accepted = waited && isShown
        if (accepted) {
            pressed = view
        } else if (!calmMotion()) {
            view.translationX = dp(7f)
            view.animate().translationX(0f).setDuration(SpringInterpolator.DURATION_MS).setInterpolator(ARRIVE).start()
        }
        return accepted
    }

    /** What the app read from the screen, on white, so that it differs from everything that somebody wrote. */
    private fun factPanel(facts: List<Pair<String, String>>): LinearLayout {
        val tight = room >= ROOM_TIGHT
        // Large text needs the whole width for a value, unless that takes too much height. A long label never fits beside one.
        // A long name or address breaks into fewer lines when it has the width of the label too.
        val last = room >= ROOM_FACTS_FIRST
        val long = facts.any { (label, value) -> label != "Text" && value.length > LONG_VALUE }
        val stacked = largeText && (!tight || last && long || facts.any { (label, _) -> label.length > SHORT_LABEL })
        val rows = if (stacked) LinearLayout(context).apply { orientation = VERTICAL } else TableLayout(context)
        rows.background = rounded(StoneColor.White, dp(24f))
        // Wide enough at the end for the sign that there is more.
        rows.setPadding(dpInt(if (tight) 12f else 16f), dpInt(if (tight) 8f else 13f), dpInt(22f), dpInt(if (tight) 8f else 13f))
        facts.forEachIndexed { index, (label, value) ->
            val gap = if (index == 0) 0 else dpInt(if (tight) 4f else 7f)
            val name = stoneText(context, DiveType.Small, StoneColor.Ink).apply { text = label }
            val said =
                stoneText(context, if (last && long) DiveType.Small else DiveType.Fact, StoneColor.Ink).apply {
                    text = value
                    if (label == "Button") {
                        background = rounded(StoneColor.KeyFill, dp(16f))
                        setPadding(dpInt(14f), dpInt(2f), dpInt(14f), dpInt(2f))
                    }
                }
            if (label == "Text") textValue = said
            if (rows is TableLayout) {
                val row = TableRow(context)
                row.addView(name, TableRow.LayoutParams().apply { marginEnd = dpInt(14f) })
                // A cell is as wide as its column; the value inside it is not.
                row.addView(
                    LinearLayout(context).apply {
                        addView(said)
                        baselineAlignedChildIndex = 0
                    },
                )
                rows.addView(row, TableLayout.LayoutParams().apply { topMargin = gap })
            } else {
                rows.addView(name, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
                rows.addView(said, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            }
        }
        // Long values wrap inside the panel.
        (rows as? TableLayout)?.setColumnShrinkable(1, true)
        return rows
    }

    /** New content rises while the stone springs to its new height. */
    private fun arrive() {
        if (!isShown || calmMotion()) return
        // The answers do not fade: their time to wait runs, so they must be seen from the start.
        answers.translationY = dp(26f)
        answers.animate().translationY(0f).setDuration(ARRIVE_MS).setInterpolator(MOVE).start()
        val parts = (0 until details.childCount).map(details::getChildAt) + listOf(time).filter { it.visibility == VISIBLE }
        parts.forEachIndexed { index, part ->
            var delay = ARRIVE_DELAY_MS + index * DiveMotion.STAGGER_MS
            // Words on the stone wait for its new color. The facts are on white and never wait.
            if (floodedCard && part !== panel) delay = max(delay, if (index == 0) FLOODED_TOP_MS else FLOODED_MS)
            part.translationY = dp(26f)
            part.alpha = 0f
            part.animate().translationY(0f).alpha(1f).setStartDelay(delay)
                .setDuration(ARRIVE_MS).setInterpolator(MOVE).start()
        }
    }

    private fun setContentColor(color: Int) {
        word.setTextColor(color)
        line.setTextColor(color)
        if (body !is Body.Result) return
        for (i in 0 until details.childCount) (details.getChildAt(i) as? TextView)?.setTextColor(color)
    }

    // ---- Time left -----------------------------------------------------------------------------

    private fun updateTime() {
        removeCallbacks(tick)
        if (needsAnswer) showTime()
    }

    /** Shows the real end of the time. Before it has started there is no number to show. */
    private fun showTime() {
        removeCallbacks(tick)
        val end = answerByMs
        timeBar.visibility = if (end == null) GONE else VISIBLE
        val left = if (end == null) 0L else (end - System.nanoTime() / 1_000_000L).coerceAtLeast(0L)
        val text = timeText(if (end == null) null else ceil(left / 1000.0).toInt(), silence)
        for (view in listOf(timeLine, scrolledTime)) if (view.text.toString() != text) view.text = text
        if (end == null) return
        timeBar.share = left.toFloat() / TaskCoordinator.ANSWER_TIMEOUT_MS
        if (left > 0 && isShown) postDelayed(tick, if (calmMotion()) SECOND_MS else TICK_MS)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateTime()
        if (isVisible) armAgain()
    }

    /** The bar can unfold or come back with a card that was made earlier. */
    private fun armAgain() {
        guard.onVisible()
        continueGuard.onVisible()
        if (body is Body.Result) return
        for (i in 0 until answers.childCount) (answers.getChildAt(i) as StonePillButton).arm()
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        if (screenState == SCREEN_STATE_ON) {
            updateTime()
            armAgain()
        } else {
            removeCallbacks(tick)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(tick)
    }

    // ---- Size ----------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        arrange(MeasureSpec.getSize(widthMeasureSpec) >= dp(WIDE_DP))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val card = (body as? Body.Request)?.card ?: return
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) return
        // Only ever tighter for one card, so that it does not go back and forth.
        while (room < ROOM_FACTS_FIRST && !factsAreSeen()) {
            room++
            fillDetails(card)
            if (fresh) arrive()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        fresh = false
    }

    /** Whoever is asked must see, without scrolling, what it is about; and all of the time and the answers. */
    private fun factsAreSeen(): Boolean =
        mustSee() <= scroll.measuredHeight && (timeLine.visibility == GONE || (timeLine.layout?.height ?: 0) <= timeLine.measuredHeight)

    /**
     * The height of the details down to the second line of the text or, without a text, to the end of the facts. When
     * the app knows no facts, the sentence is all there is to say about an approval, so it counts too.
     */
    private fun mustSee(): Int {
        val card = (body as? Body.Request)?.card
        val approval = card != null && CardAction.APPROVE in card.actions
        var y = 0
        for (i in 0 until details.childCount) {
            val part = details.getChildAt(i)
            if (part === scrolledTime) continue
            y += (part.layoutParams as LayoutParams).topMargin
            if (part === panel) return y + mustSeeOfPanel(part as LinearLayout)
            y += part.measuredHeight
            if (panel == null && !approval && part is TextView && part.text == card?.title) return y
        }
        return y
    }

    private fun mustSeeOfPanel(rows: LinearLayout): Int {
        var y = rows.paddingTop
        val text = textValue
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i)
            y += (row.layoutParams as LayoutParams).topMargin
            val lines = text?.takeIf { row === it || row === it.parent.parent }?.layout
            y += lines?.getLineBottom(min(lines.lineCount, SEEN_LINES) - 1) ?: row.measuredHeight
        }
        return y
    }

    /** The height that the open card needs before it has to give way. Whoever hosts it can make room for that. */
    fun leastHeight(widthPx: Int): Int {
        least?.let { (width, height) -> if (width == widthPx) return height }
        val card = (body as? Body.Request)?.card
        if (card != null && room != ROOM_ENOUGH) {
            room = ROOM_ENOUGH
            fillDetails(card)
        }
        measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        // This was no real layout pass.
        requestLayout()
        val asked = if (wide == true) max(mustSee(), footer.measuredHeight) else mustSee() + footer.measuredHeight
        val height = head.measuredHeight + asked + bodyBox.paddingBottom
        least = widthPx to height
        return height
    }

    /** Facts and answers side by side where the screen is wide and low. */
    private fun arrange(wide: Boolean) {
        if (wide == this.wide) return
        this.wide = wide
        val match = LayoutParams.MATCH_PARENT
        val wrap = LayoutParams.WRAP_CONTENT
        bodyBox.orientation = if (wide) HORIZONTAL else VERTICAL
        bodyBox.gravity = if (wide) Gravity.BOTTOM else Gravity.TOP
        scroll.layoutParams = if (wide) LayoutParams(0, wrap, 1f) else LayoutParams(match, wrap, 1f)
        placeBody()
    }

    private fun rounded(color: Int, radius: Float) =
        GradientDrawable().apply {
            cornerRadius = radius
            setColor(color)
        }

    /** Keeps the buttons on the screen, also in landscape and with large text. */
    private class LimitedScrollView(context: Context) : ScrollView(context) {
        init {
            // Always visible where something is hidden, so nobody answers without knowing that there is more.
            isScrollbarFadingEnabled = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                verticalScrollbarThumbDrawable =
                    GradientDrawable().apply {
                        setColor(StoneColor.Ink)
                        cornerRadius = dp(2f)
                    }
            }
        }

        private val stone = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arrow =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = StoneColor.White
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

        /** A stone with an arrow at the lower corner says that more is below. */
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (!canScrollVertically(1)) return
            val radius = dp(11f)
            val x = width - radius
            val y = scrollY + height - radius
            stone.color = StoneColor.Ink
            canvas.drawCircle(x, y, radius, stone)
            arrow.strokeWidth = dp(2.5f)
            canvas.drawLine(x, y - dp(5f), x, y + dp(5f), arrow)
            canvas.drawLine(x - dp(4f), y + dp(1f), x, y + dp(5f), arrow)
            canvas.drawLine(x + dp(4f), y + dp(1f), x, y + dp(5f), arrow)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val low = resources.displayMetrics.run { widthPixels > heightPixels }
            var limit = (resources.displayMetrics.heightPixels * if (low) LOW_DETAILS_SHARE else MAX_DETAILS_SHARE).toInt()
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) limit = min(limit, MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }

    /** Drains with the time that is left. The words below it say the same, so screen readers skip it. */
    @SuppressLint("ViewConstructor")
    private class TimeBar(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        var share = 1f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val radius = height / 2f
            paint.color = StoneColor.White
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
            paint.color = StoneColor.Ink
            canvas.drawRoundRect(0f, 0f, width * share, height.toFloat(), radius, radius, paint)
        }
    }

    private companion object {
        const val MAX_DETAILS_SHARE = 0.5f
        const val LOW_DETAILS_SHARE = 0.8f

        /** What gives way, one after the other. Each keeps the ones before it. The facts and the answers stay. */
        const val ROOM_ENOUGH = 0

        /** The words of the time scroll with the details. The bar that drains stays. */
        const val ROOM_TIME_SCROLLS = 1

        /** Smaller question, gaps and answers. */
        const val ROOM_TIGHT = 2

        /** The facts come before the question, and long ones get smaller letters. */
        const val ROOM_FACTS_FIRST = 3
        const val SEEN_LINES = 2
        const val SHORT_LABEL = 8
        const val LONG_VALUE = 24
        const val RESULT_VISIBLE_MS = 8_000L
        const val LARGE_TEXT = 1.3f
        const val WIDE_DP = 520f
        const val LINE_ROWS = 3

        /** Against 1 for the details, so that two answers fit side by side with large text. */
        const val ANSWERS_SHARE = 1.3f
        const val STACKED_SHARE = 0.8f

        /** Longer lines get the whole width. */
        const val LONG_LINE = 48
        const val ARRIVE_MS = 600L
        const val ARRIVE_DELAY_MS = 120L
        const val FLOODED_TOP_MS = 260L
        const val FLOODED_MS = 430L
        const val TICK_MS = 100L
        const val SECOND_MS = 1_000L
        val ARRIVE = SpringInterpolator()
        val MOVE = SpringInterpolator(SpringCurve.Move)
    }
}

/** Null [seconds] means that the time has not started yet. */
internal fun timeText(seconds: Int?, silence: String): String =
    when {
        seconds == null -> if (silence.startsWith("Then ")) "Without an answer, ${silence.removePrefix("Then ")}" else silence
        seconds == 1 -> "1 second left. $silence"
        else -> "$seconds seconds left. $silence"
    }
