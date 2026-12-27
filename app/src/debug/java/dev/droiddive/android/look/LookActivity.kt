package dev.droiddive.android.look

import android.animation.ValueAnimator
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * "DroidDive states", in debug builds only: steps through every state of the floating bar, its cards and its drawings.
 * It uses the real views with made-up data. Its buttons do nothing but say that they were pressed.
 */
class LookActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var title: TextView
    private lateinit var animationsButton: Button
    private lateinit var lettersButton: Button
    private lateinit var playButton: Button
    private var stage: LookStage? = null

    private var index = 0
    private val phoneAnimates = ValueAnimator.areAnimatorsEnabled()
    private var animations = phoneAnimates
    private var largeLetters = false
    private var playing = false
    private val next = Runnable { step(1) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            index = it.getInt(INDEX).coerceIn(LookScenes.all.indices)
            animations = it.getBoolean(ANIMATIONS, phoneAnimates)
            largeLetters = it.getBoolean(LETTERS)
        }
        title = TextView(this).apply { setPadding(dp(16), dp(8), dp(16), 0) }
        val buttons = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun button(label: String, onPress: () -> Unit) =
            Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { onPress() }
                buttons.addView(this)
            }
        button("Back") { step(-1) }
        button("Next") { step(1) }
        button("Again") { again() }
        playButton =
            button("") {
                playing = !playing
                label()
                planNext()
            }
        animationsButton =
            button("") {
                animations = !animations
                if (!applyAnimations(animations)) {
                    animations = !animations
                    title.text = "This phone does not allow it. Use “Animator duration scale” in the developer options."
                } else {
                    label()
                    again()
                }
            }
        lettersButton =
            button("") {
                largeLetters = !largeLetters
                label()
                newStage()
            }
        root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(HorizontalScrollView(this@LookActivity).apply { addView(buttons) })
                setOnApplyWindowInsetsListener { view, insets -> insets.also { keepClear(view, it) } }
            }
        setContentView(root)
        applyAnimations(animations)
        label()
        newStage()
    }

    @Suppress("DEPRECATION")
    private fun keepClear(view: View, insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        } else {
            view.setPadding(
                insets.systemWindowInsetLeft,
                insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom,
            )
        }
    }

    private fun newStage() {
        stage?.let(root::removeView)
        val fresh =
            LookStage(LookStage.context(this, if (largeLetters) LARGE else 1f)) { pressed ->
                title.text = "Pressed: $pressed. Nothing was done."
            }
        stage = fresh
        root.addView(fresh, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        fresh.show(LookScenes.start)
        fresh.postDelayed(::show, SETTLE_MS)
    }

    private fun step(by: Int) {
        index = (index + by).mod(LookScenes.all.size)
        show()
    }

    /** Plays the current state once more, from the bar that only listens. */
    private fun again() {
        val now = stage ?: return
        now.show(LookScenes.start)
        now.postDelayed({ if (stage === now) show() }, SETTLE_MS)
    }

    private fun show() {
        val scene = LookScenes.all[index]
        title.text = "${index + 1} of ${LookScenes.all.size}: ${scene.name}"
        stage?.show(scene)
        planNext()
    }

    private fun planNext() {
        root.removeCallbacks(next)
        if (playing) root.postDelayed(next, PLAY_MS)
    }

    private fun label() {
        playButton.text = if (playing) "Pause" else "Play all"
        animationsButton.text = if (animations) "Animations: on" else "Animations: off"
        lettersButton.text = if (largeLetters) "Text: 200%" else "Text: normal"
    }

    override fun onStart() {
        super.onStart()
        applyAnimations(animations)
        planNext()
    }

    override fun onStop() {
        super.onStop()
        root.removeCallbacks(next)
        // The rest of the app shares this process.
        applyAnimations(phoneAnimates)
    }

    /** Leaves the phone's own setting alone as long as it is what is wanted. */
    private fun applyAnimations(on: Boolean): Boolean =
        ValueAnimator.areAnimatorsEnabled() == on || LookStage.setAnimations(on)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(INDEX, index)
        outState.putBoolean(ANIMATIONS, animations)
        outState.putBoolean(LETTERS, largeLetters)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val INDEX = "index"
        const val ANIMATIONS = "animations"
        const val LETTERS = "letters"
        const val LARGE = 2f
        const val SETTLE_MS = 1_000L
        const val PLAY_MS = 3_500L
    }
}
