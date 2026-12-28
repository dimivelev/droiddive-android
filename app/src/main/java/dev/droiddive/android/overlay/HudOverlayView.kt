package dev.droiddive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PointF
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.isActive
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The floating bar: the stone of the voice, above it the stone of the task, or both folded to one round stone.
 *
 * The window has the size of this view and is not resized during a movement. It has the final size before something
 * grows and keeps the old one until something has shrunk, so at rest nothing invisible takes touches meant for the app
 * below. Main thread only, except [render].
 */
class HudOverlayView(
    context: Context,
    private val callbacks: OverlayController.Callbacks,
) : ViewGroup(context) {
    internal var host: HudWindowHost? = null

    /** Where the window belongs now. */
    internal var place = BarPlace(0, 0)
        private set

    private val taskCard = TaskCardView(context, callbacks)
    private val voice = BarVoiceStone(context, ::onVoice, { setMenuOpen(!menuOpen) }, ::onMenuItem)
    private val folding = BarFolded(context) { callbacks.onStopTask() }
    private val foldedGroup = FoldedGroup(context)
    private val openGroup = OpenGroup(context)

    private var lastState = AgentUiState()
    private var rendered = false
    private var rendering = false
    private var geometry = readGeometry(fresh = true)

    // The bar is above the keyboard's place by default: Android draws a keyboard over windows like this one.
    private var atTop = true
    private var menuOpen = false

    /** How far from its edge the person left the open bar, and the finger that moves it now. */
    private var away = 0
    private var dragging = false
    private var fingerY = 0f
    private var fingerOnBar = false
    private var dragFrom = 0
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** Most of the open bar is buttons, and a finger that taps one often moves a little. */
    private val dragSlop = slop * 2
    private var decidedFor: Pair<String, OverlayScreenBounds>? = null
    private var voiceMakesWay = false

    /** Where the bar is going, and [fold] how far it is: 0 is open, 1 is folded. */
    private var folded = false
    private val fold = Glide(0f) { onFoldMoved() }
    private var foldRight = true
    private var foldY = 0

    /** How far the task stone is there. It stays in the layout until it has left. */
    private val presence = Glide(0f) { applyPresence() }
    private var taskWanted = false

    private var slideFrom = place
    private var slideGoal = place
    private val slide = Glide(1f) { moveWindow(slideFrom.towards(slideGoal, it)) }

    private val gap = dpInt(GAP_DP)

    init {
        clipChildren = false
        addView(foldedGroup)
        addView(openGroup)
        foldedGroup.visibility = GONE
        taskCard.visibility = GONE
        taskCard.stone.overApps = true
        taskCard.stone.onShownHeight = ::applyOffsets
        taskCard.onShownChanged = { if (!rendering && rendered) refresh() }
        voice.stone.onShownHeight = ::applyOffsets
        applyAnchor()
        place = geometry.open(atTop)
        setUpDrag()
        render(AgentUiState())
    }

    // ---- State ---------------------------------------------------------------------------------

    /** Applies [state]. Safe to call from any thread. */
    fun render(state: AgentUiState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            post { render(state) }
            return
        }
        checkScreen()
        // The session publishes the same state again and again.
        if (rendered && state == lastState) return
        val failed = state.phase == AgentPhase.ERROR && lastState.phase != AgentPhase.ERROR
        lastState = state
        rendered = true
        rendering = true
        taskCard.render(state)
        rendering = false
        if (failed) setFolded(false)
        refresh()
    }

    private fun refresh() {
        if (taskCard.needsAnswer) {
            menuOpen = false
            setFolded(false)
            // A card has its fixed place at the edge, at once: there it fits, and nothing moves under a finger.
            dragging = false
            if (!folded && !fold.isMoving && place != restPlace()) {
                slide.stop()
                moveWindow(restPlace())
            }
        }
        refreshPresence()
        voice.render(lastState, taskCard.needsAnswer, menuOpen, atTop, geometry)
        voice.stone.visibility = if (makesWay()) GONE else VISIBLE
        refreshFolded()
    }

    /**
     * Nobody may say yes to something they had no room to read. So the voice makes way for a card that could not
     * show what it is about, on a low or small screen or with large text. The menu and Mute are away for that time.
     *
     * Decided once for each card and screen. If the voice went away later, the card would move, and a press meant for
     * Mute could land on an answer.
     */
    private fun makesWay(): Boolean {
        val request = lastState.task?.takeIf { it.isActive() }?.pending ?: lastState.directRequest
        if (!taskCard.needsAnswer || request == null) {
            decidedFor = null
            return false
        }
        val now = request.id to geometry.bounds
        if (decidedFor != now) {
            decidedFor = now
            // The time comes later, when voice has read the card.
            val time = if (request.answerByMs == null) dp(15f) + dp(20f) * resources.configuration.fontScale else 0f
            voiceMakesWay = isTooShortForBoth(time.roundToInt())
        }
        return voiceMakesWay
    }

    private fun isTooShortForBoth(reserve: Int): Boolean {
        val width = MeasureSpec.makeMeasureSpec(geometry.width, MeasureSpec.EXACTLY)
        voice.row.measure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return taskCard.leastHeight(geometry.width) + reserve + gap + voice.row.measuredHeight > geometry.maxHeight
    }

    private fun refreshFolded() {
        val task = taskLook(lastState)?.takeIf { showsTask() }
        val voiceNow = voiceLook(lastState)
        val had = folding.height
        folding.render(task?.signal ?: voiceNow.signal, task?.word ?: voiceNow.word, lastState.task.isActive())
        folding.stop.visibility = if (folding.stopWanted) VISIBLE else GONE
        if (folding.height == had) return
        requestLayout()
        if (isFoldedAtRest()) slideTo(restPlace())
    }

    private fun showsTask(): Boolean = taskCard.wantsShown && lastState.phase != AgentPhase.ERROR

    private fun onVoice(action: VoiceAction) {
        when (action) {
            VoiceAction.START -> callbacks.onOpenApp()
            VoiceAction.CANCEL -> callbacks.onStop()
            // While DroidDive speaks, the session takes this for an interruption.
            VoiceAction.MUTE, VoiceAction.UNMUTE, VoiceAction.INTERRUPT -> callbacks.onToggleMute()
        }
    }

    private fun onMenuItem(item: BarMenuItem) {
        when (item) {
            BarMenuItem.FOLD -> setFolded(true)
            BarMenuItem.MOVE -> moveBar(toTop = !atTop)
            BarMenuItem.OPEN_APP -> {
                setMenuOpen(false)
                callbacks.onOpenApp()
            }
            BarMenuItem.END_SESSION -> {
                setMenuOpen(false)
                callbacks.onStop()
            }
        }
    }

    internal fun setMenuOpen(open: Boolean) {
        val next = open && !folded && !taskCard.needsAnswer
        if (next == menuOpen) return
        menuOpen = next
        refresh()
    }

    internal fun moveBar(toTop: Boolean) {
        if (toTop == atTop) return
        atTop = toTop
        away = 0
        menuOpen = false
        applyAnchor()
        refresh()
        if (!folded) slideTo(restPlace())
    }

    private fun applyAnchor() {
        val anchor = if (atTop) StoneLayout.Anchor.TOP else StoneLayout.Anchor.BOTTOM
        voice.stone.anchor = anchor
        taskCard.stone.anchor = anchor
        applyOffsets()
    }

    /** The middle of the signal that drawings on the screen start from. */
    internal fun signalCenterInWindow(): PointF? {
        val mark: View =
            when {
                folded -> folding.mark
                taskCard.visibility == VISIBLE && taskWanted -> taskCard.signalView
                else -> voice.mark
            }
        if (!mark.isLaidOut || mark.width == 0) return null
        val at = IntArray(2).also(mark::getLocationInWindow)
        return PointF(at[0] + mark.width / 2f, at[1] + mark.height / 2f)
    }

    // ---- The task stone arrives and leaves -----------------------------------------------------

    private fun refreshPresence() {
        val wanted = taskCard.wantsShown
        if (wanted == taskWanted) return
        taskWanted = wanted
        val still = calmMotion() || !openGroup.isShown || !openGroup.isLaidOut
        if (wanted) {
            if (taskCard.visibility != VISIBLE) {
                // So that it does not start from the height of the last task.
                taskCard.stone.visibility = GONE
                taskCard.stone.visibility = VISIBLE
                taskCard.visibility = VISIBLE
            }
            if (still) presence.jump(1f) else presence.to(1f, curve = ARRIVE)
        } else if (still) {
            presence.jump(0f)
            taskCard.visibility = GONE
        } else {
            presence.to(0f, LEAVE_MS, AccelerateInterpolator()) { taskCard.visibility = GONE }
        }
    }

    private fun applyPresence() {
        val there = presence.value.coerceAtMost(1f)
        val scale = LEAST_SCALE + (1 - LEAST_SCALE) * there
        taskCard.scaleX = scale
        taskCard.scaleY = scale
        taskCard.alpha = if (taskWanted) 1f else there.coerceIn(0f, 1f)
        applyOffsets()
    }

    /** Keeps the gap between the stones while one of them grows, shrinks, arrives or leaves. */
    private fun applyOffsets() {
        val taskThere = taskCard.visibility == VISIBLE && taskCard.height > 0
        // The spring goes past its goal, but the window ends there.
        val there = presence.value.coerceAtMost(1f)
        if (atTop) {
            voice.stone.translationY =
                if (taskThere) (taskCard.stone.shownHeightPx + gap) * there - (taskCard.height + gap) else 0f
            taskCard.translationY = 0f
        } else {
            voice.stone.translationY = 0f
            val arriving = if (taskWanted) (1 - there) * dp(ARRIVE_FROM_DP) else 0f
            val shrunk = if (voice.stone.visibility == VISIBLE) voice.stone.height - voice.stone.shownHeightPx else 0
            taskCard.translationY = arriving + shrunk
        }
    }

    // ---- Folding -------------------------------------------------------------------------------

    private fun isFoldedAtRest() = folded && !fold.isMoving

    internal fun setFolded(next: Boolean) {
        if (next == folded || (next && taskCard.needsAnswer)) return
        val wasMoving = fold.isMoving
        folded = next
        menuOpen = false
        val still = calmMotion() || !isLaidOut || !isShown
        openGroup.visibility = VISIBLE
        foldedGroup.visibility = VISIBLE
        if (next) {
            voice.stone.finishHeight()
            taskCard.stone.finishHeight()
        }
        voice.render(lastState, taskCard.needsAnswer, false, atTop, geometry)
        refreshFolded()
        if (still) {
            fold.jump(if (next) 1f else 0f)
            onFolded()
            return
        }
        if (next) {
            val open = openPlace()
            val side = geometry.folded(foldRight, 0, folding.size, folding.height).x
            slideTo(open.copy(x = side - foldedX()))
        } else {
            if (!wasMoving) {
                // The window gets its open size now. It is put so that the round stone stays where it is.
                val x = place.x - foldedX()
                val top = place.countedFrom(false, geometry.bounds.height, folding.height)
                moveWindow(BarPlace(x, top.y).countedFrom(!atTop, geometry.bounds.height, folding.height))
            }
            slideTo(openPlace())
        }
        requestLayout()
        fold.to(if (next) 1f else 0f) { onFolded() }
    }

    private fun onFolded() {
        slide.stop()
        if (folded) {
            openGroup.visibility = GONE
            foldY = openPlace().countedFrom(false, geometry.bounds.height, folding.height).y
        } else {
            foldedGroup.visibility = GONE
            moveMarks(null, 0f, 0f)
        }
        moveWindow(restPlace())
        requestLayout()
    }

    private fun onFoldMoved() {
        openGroup.alpha = (1 - fold.value * FADE_SPEED).coerceIn(0f, 1f)
        if (width > 0) placeFolded()
    }

    /** Where the round stone stands in the window while that has its open size. */
    private fun foldedX(): Int = if (foldRight) geometry.width - folding.size else 0

    private fun placeFolded() {
        if (foldedGroup.visibility != VISIBLE) return
        if (isFoldedAtRest()) {
            folding.place(1f, 0, folding.size, 0, 0)
            return
        }
        val task = showsTask() && taskCard.visibility == VISIBLE
        val rowTop = openGroup.top + (if (task) taskCard.y + hiddenAbove(taskCard.stone) else voice.stone.y + voice.row.y).toInt()
        val top = if (atTop) 0 else height - folding.height
        folding.place(fold.value, rowTop, geometry.width, foldedX(), top)
        // The signal in the row goes along, so that there is only one while the row fades.
        moveMarks(if (task) taskCard.signalView else voice.mark, folding.stone.left.toFloat(), (folding.stone.top - rowTop).toFloat())
    }

    private fun hiddenAbove(stone: StoneLayout): Int = if (atTop) 0 else stone.height - stone.shownHeightPx

    private fun moveMarks(moving: View?, x: Float, y: Float) {
        for (mark in listOf(voice.mark, taskCard.signalView)) {
            mark.translationX = if (mark === moving) x else 0f
            mark.translationY = if (mark === moving) y else 0f
        }
    }

    // ---- Window --------------------------------------------------------------------------------

    private fun restPlace(): BarPlace =
        if (folded) geometry.folded(foldRight, foldY, folding.size, folding.height) else openPlace()

    private fun openPlace(): BarPlace = geometry.open(atTop, if (taskCard.needsAnswer) 0 else away, openGroup.measuredHeight)

    /** The bar may have grown past the edge of the screen, or have room again for where the person left it. */
    private fun keepInPlace() {
        if (folded || fold.isMoving || dragging) return
        val goal = restPlace()
        if (goal != if (slide.isMoving) slideGoal else place) slideTo(goal)
    }

    private fun moveWindow(next: BarPlace) {
        place = next
        host?.place(next)
    }

    private fun slideTo(goal: BarPlace, arriving: Boolean = false) {
        slide.stop()
        if (goal == place) return
        if (calmMotion() || !isLaidOut || !isShown) {
            moveWindow(goal)
            return
        }
        slideFrom = place.countedFrom(goal.fromBottom, geometry.bounds.height, height)
        slideGoal = goal
        slide.jump(0f)
        slide.to(1f, curve = if (arriving) ARRIVE else MOVE)
    }

    private fun readGeometry(fresh: Boolean): BarGeometry {
        val metrics = resources.displayMetrics
        val bounds =
            host?.screenBounds(fresh) ?: OverlayScreenBounds(metrics.widthPixels, metrics.heightPixels, 0, 0, 0, 0)
        return BarGeometry(bounds, metrics.density)
    }

    /** Rotation, another window size, or a keyboard. */
    internal fun checkScreen(fresh: Boolean = false) {
        val next = readGeometry(fresh)
        if (next.bounds == geometry.bounds) return
        geometry = next
        dragging = false
        settle()
        if (menuOpen) {
            menuOpen = false
            voice.refit()
        }
        moveWindow(restPlace())
        if (rendered) refresh()
        requestLayout()
    }

    /** Ends the movements of the bar at once. */
    private fun settle() {
        slide.stop()
        if (!fold.isMoving) return
        fold.jump(if (folded) 1f else 0f)
        onFolded()
    }

    /** A bar that is hidden because the session ended comes back open. Hiding for a capture is INVISIBLE. */
    override fun setVisibility(visibility: Int) {
        if (visibility == GONE && this.visibility != GONE) {
            settle()
            setFoldedNow()
            setMenuOpen(false)
        }
        super.setVisibility(visibility)
    }

    private fun setFoldedNow() {
        if (!folded) return
        folded = false
        openGroup.visibility = VISIBLE
        fold.jump(0f)
        onFolded()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        checkScreen(fresh = true)
        moveWindow(restPlace())
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        settle()
        presence.jump(if (taskWanted) 1f else 0f)
        if (!taskWanted) taskCard.visibility = GONE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        checkScreen(fresh = true)
        // The new insets may arrive a moment later.
        post { checkScreen(fresh = true) }
    }

    // ---- Size ----------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val given = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else 0
        val exact = MeasureSpec.makeMeasureSpec(geometry.width, MeasureSpec.EXACTLY)
        var height = 0
        if (openGroup.visibility != GONE) {
            openGroup.measure(exact, MeasureSpec.makeMeasureSpec(geometry.maxHeight, MeasureSpec.AT_MOST))
            height = openGroup.measuredHeight
        }
        if (foldedGroup.visibility != GONE) height = max(height, folding.height)
        // Android first offers a window of 320dp and uses it if nobody asks for more. So the size is asked for anyway.
        val width = if (isFoldedAtRest()) folding.size else geometry.width
        setMeasuredDimension(if (given > 0) given else width, height)
        foldedGroup.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val top = if (atTop) 0 else height - openGroup.measuredHeight
        if (openGroup.visibility != GONE) openGroup.layout(0, top, openGroup.measuredWidth, top + openGroup.measuredHeight)
        foldedGroup.layout(0, 0, foldedGroup.measuredWidth, foldedGroup.measuredHeight)
        placeFolded()
        applyOffsets()
        if (away > 0) post(::keepInPlace)
    }

    // ---- Touch ---------------------------------------------------------------------------------

    /** This app's own gestures may land on the bar. They must never press a button of it. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        CardPressGuard.isInjected(event.flags, event.deviceId) || super.dispatchTouchEvent(event)

    /** The open bar follows the finger up and down, from any part of it. A tap still presses what is under it. */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fingerY = event.rawY
                dragging = false
                // An open menu may scroll, so then only the row above it moves the bar.
                val row = IntArray(2).also(voice.row::getLocationInWindow)[1] - IntArray(2).also(::getLocationInWindow)[1]
                fingerOnBar = !menuOpen || event.y.toInt() in row..row + voice.row.height
            }
            MotionEvent.ACTION_MOVE -> return startsDrag(event)
        }
        return false
    }

    private fun startsDrag(event: MotionEvent): Boolean {
        val may = fingerOnBar && !folded && !fold.isMoving && !taskCard.needsAnswer
        if (!may || abs(event.rawY - fingerY) <= dragSlop) return false
        slide.stop()
        dragging = true
        dragFrom = place.countedFrom(false, geometry.bounds.height, height).y
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Touches that no button took, such as on the signal, come here from the start.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return !folded
        if (!dragging && !(event.actionMasked == MotionEvent.ACTION_MOVE && startsDrag(event))) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val top = dragFrom + (event.rawY - fingerY).roundToInt()
                val least = geometry.open(true).y
                val inside = geometry.open(true, top - least, height)
                moveWindow(inside.countedFrom(!atTop, geometry.bounds.height, height))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> leaveHere()
        }
        return true
    }

    /** The bar stays where the finger left it, and grows toward the middle of the screen from there. */
    private fun leaveHere() {
        dragging = false
        val top = place.countedFrom(false, geometry.bounds.height, height).y
        val upper = geometry.isUpper(top, height)
        val here = place.countedFrom(!upper, geometry.bounds.height, height)
        away = here.y - geometry.open(upper).y
        if (upper != atTop) {
            atTop = upper
            applyAnchor()
            refresh()
            requestLayout()
        }
        moveWindow(here)
    }

    /** The folded stone follows the finger and springs to the nearer side. A tap opens the bar. */
    @SuppressLint("ClickableViewAccessibility")
    private fun setUpDrag() {
        var downX = 0f
        var downY = 0f
        var start = place
        var dragging = false
        folding.stone.setOnClickListener { setFolded(false) }
        folding.stone.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    if (isFoldedAtRest()) slide.stop()
                    start = place
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (isFoldedAtRest() && (dragging || hypot(dx, dy) > slop)) {
                        dragging = true
                        moveWindow(
                            geometry.dragged(start.x + dx.roundToInt(), start.y + dy.roundToInt(), folding.size, folding.height),
                        )
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (dragging && isFoldedAtRest()) {
                        foldRight = geometry.isRight(place.x, folding.size)
                        foldY = place.y
                        slideTo(restPlace(), arriving = true)
                    } else if (isFoldedAtRest()) {
                        slideTo(restPlace())
                        if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
                    }
            }
            true
        }
    }

    // ---- Groups --------------------------------------------------------------------------------

    /** Both groups are there while the bar folds or opens. Only the one it is going to takes touches. */
    private inner class FoldedGroup(context: Context) : ViewGroup(context) {
        init {
            clipChildren = false
            addView(folding.stone)
            addView(folding.stop)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

        // BarFolded.place puts the children, also between two layouts.
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit

        // A press that began here ends here, also if the bar opens by itself meanwhile.
        override fun dispatchTouchEvent(event: MotionEvent): Boolean =
            (folded || event.actionMasked != MotionEvent.ACTION_DOWN) && super.dispatchTouchEvent(event)
    }

    private inner class OpenGroup(context: Context) : ViewGroup(context) {
        init {
            clipChildren = false
            addView(taskCard)
            addView(voice.stone)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = MeasureSpec.getSize(heightMeasureSpec)
            if (voice.stone.visibility == GONE) {
                taskCard.measure(widthMeasureSpec, atMost(limit))
                setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), taskCard.measuredHeight)
                return
            }
            voice.stone.measure(widthMeasureSpec, atMost(limit))
            if (taskCard.visibility == GONE) {
                setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), voice.stone.measuredHeight)
                return
            }
            taskCard.measure(widthMeasureSpec, atMost(limit))
            val over = voice.stone.measuredHeight + gap + taskCard.measuredHeight - limit
            if (over > 0) {
                // The menu scrolls if it is open. Otherwise the details of the card do.
                val gives = if (menuOpen) voice.stone else taskCard
                gives.measure(widthMeasureSpec, atMost(max(0, gives.measuredHeight - over)))
            }
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec),
                min(limit, voice.stone.measuredHeight + gap + taskCard.measuredHeight),
            )
        }

        private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var top = 0
            if (taskCard.visibility != GONE) {
                taskCard.layout(0, 0, taskCard.measuredWidth, taskCard.measuredHeight)
                taskCard.pivotX = taskCard.width * PIVOT_X
                taskCard.pivotY = taskCard.height.toFloat()
                top = taskCard.measuredHeight + gap
            }
            if (voice.stone.visibility != GONE) voice.stone.layout(0, top, voice.stone.measuredWidth, top + voice.stone.measuredHeight)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked != MotionEvent.ACTION_DOWN) return super.dispatchTouchEvent(event)
            if (folded) return false
            // A stone that is leaving takes no more presses.
            val leaving = taskCard.visibility == VISIBLE && !taskWanted
            if (leaving && event.y < taskCard.bottom && event.y < voice.stone.y) return true
            return super.dispatchTouchEvent(event)
        }
    }

    private companion object {
        const val GAP_DP = 7f
        const val ARRIVE_FROM_DP = 70f
        const val LEAST_SCALE = 0.6f
        const val LEAVE_MS = 320L

        /** The words are gone after the first part of folding. */
        const val FADE_SPEED = 2.5f

        /** The task stone grows from above the signal of the voice. */
        const val PIVOT_X = 0.12f
    }
}
