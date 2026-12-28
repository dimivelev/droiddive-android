package dev.droiddive.android.look

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.droiddive.android.overlay.BarPlace
import dev.droiddive.android.overlay.CardAction
import dev.droiddive.android.overlay.HudOverlayView
import dev.droiddive.android.overlay.HudWindowHost
import dev.droiddive.android.overlay.InkOverlayView
import dev.droiddive.android.overlay.OverlayController
import dev.droiddive.android.overlay.OverlayScreenBounds

/**
 * A stand-in for the screen: a page of another app, over it the real bar and over that the real drawings. Nothing here
 * reaches a session, the microphone, the network or the phone. A press only calls [onPress] with its name.
 */
@SuppressLint("ViewConstructor")
internal class LookStage(context: Context, onPress: (String) -> Unit) : FrameLayout(context) {
    /** Space of the system bars, in pixels. */
    var bars = Rect()
        set(value) {
            field = value
            hud.checkScreen(fresh = true)
        }

    /** The edge the bar is at, except in a scene that moves it. */
    var barAtTop = true

    val hud: HudOverlayView = HudOverlayView(context, NamedPresses(onPress))
    val ink = InkOverlayView(context)

    /** Has the size of the bar and cuts what is outside, as the bar's own window does. */
    private val hudWindow = FrameLayout(context)

    init {
        addView(LookPage(context), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        hudWindow.addView(hud, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(hudWindow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(ink, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ink.alpha = INK_WINDOW_ALPHA
        ink.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ink.stoneSource = ::signalOnScreen
        hud.host =
            object : HudWindowHost {
                override fun screenBounds(fresh: Boolean): OverlayScreenBounds {
                    val metrics = resources.displayMetrics
                    return OverlayScreenBounds(
                        width = if (width > 0) width else metrics.widthPixels,
                        height = if (height > 0) height else metrics.heightPixels,
                        left = bars.left,
                        top = bars.top,
                        right = bars.right,
                        bottom = bars.bottom,
                    )
                }

                override fun place(place: BarPlace) = moveHud(place)
            }
        moveHud(hud.place)
    }

    /** Shows [scene] from whatever is there now, with the movement in between. */
    fun show(scene: LookScene) {
        hud.setMenuOpen(false)
        if (scene.does != LookScene.Does.FOLD) hud.setFolded(false)
        hud.moveBar(toTop = barAtTop != (scene.does == LookScene.Does.MOVE))
        hud.render(scene.state())
        ink.setShapes(scene.ink)
        when (scene.does) {
            LookScene.Does.FOLD -> hud.setFolded(true)
            LookScene.Does.OPEN_MENU -> hud.setMenuOpen(true)
            LookScene.Does.MOVE, LookScene.Does.NOTHING -> Unit
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { hud.checkScreen(fresh = true) }
    }

    @SuppressLint("RtlHardcoded")
    private fun moveHud(place: BarPlace) {
        val params = hudWindow.layoutParams as LayoutParams
        params.gravity = (if (place.fromBottom) Gravity.BOTTOM else Gravity.TOP) or Gravity.LEFT
        params.setMargins(place.x, if (place.fromBottom) 0 else place.y, 0, if (place.fromBottom) place.y else 0)
        hudWindow.layoutParams = params
    }

    /** As OverlayController does it, but this window is larger than the bar. */
    private fun signalOnScreen(): PointF? {
        val signal = hud.signalCenterInWindow() ?: return null
        val onScreen = IntArray(2).also(hud::getLocationOnScreen)
        val inWindow = IntArray(2).also(hud::getLocationInWindow)
        return PointF(signal.x + onScreen[0] - inWindow[0], signal.y + onScreen[1] - inWindow[1])
    }

    private class NamedPresses(private val onPress: (String) -> Unit) : OverlayController.Callbacks {
        override fun onToggleMute() = onPress("Mute, Unmute or Interrupt")

        override fun onStop() = onPress("End session or Cancel")

        override fun onOpenApp() = onPress("Open app, Start or Try again")

        override fun onStopTask() = onPress("Stop task")

        override fun onContinueTask() = onPress("Continue task")

        override fun onCardAction(requestId: String, action: CardAction) = onPress("Card: $action")
    }

    companion object {
        /** OverlayController draws the ink window with this alpha, because of Android's limit for such windows. */
        private const val INK_WINDOW_ALPHA = 0.79f

        /** A context for a stage with letters [fontScale] times as large as normal. */
        fun context(base: Context, fontScale: Float): Context {
            val configuration = Configuration(base.resources.configuration)
            configuration.fontScale = fontScale
            return ContextThemeWrapper(
                base.createConfigurationContext(configuration),
                android.R.style.Theme_Material_Light_NoActionBar,
            )
        }

        /**
         * Does for this process what "Animator duration scale" in the developer options does for the phone. Android
         * has no public call for it. Returns false if it did not work.
         */
        @SuppressLint("SoonBlockedPrivateApi", "DiscouragedPrivateApi")
        fun setAnimations(on: Boolean): Boolean {
            runCatching {
                ValueAnimator::class.java
                    .getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                    .invoke(null, if (on) 1f else 0f)
            }
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled() == on
        }
    }
}

/** A page of some other app. The places of its row, switch and button are in [LookTargets]. */
private class LookPage(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(PAGE)
        letters.textSize = 16f * density
        for (index in 0 until ROWS) {
            val top = h * (0.10f + index * 0.10f)
            fill.color = ROW
            canvas.drawRoundRect(w * 0.04f, top, w * 0.96f, top + h * 0.08f, 12 * density, 12 * density, fill)
            letters.color = TEXT
            canvas.drawText(NAMES[index % NAMES.size], w * 0.08f, top + h * 0.04f + 6 * density, letters)
            fill.color = SWITCH
            val middle = top + h * 0.04f
            canvas.drawRoundRect(w * 0.88f - 20 * density, middle - 11 * density, w * 0.88f + 20 * density, middle + 11 * density, 11 * density, 11 * density, fill)
        }
    }

    private companion object {
        const val PAGE = 0xFFEDEDF2.toInt()
        const val ROW = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFF33343B.toInt()
        const val SWITCH = 0xFF9FA3B0.toInt()
        const val ROWS = 9
        val NAMES = listOf("Display", "Sound", "Text size", "Wallpaper", "Battery", "Storage", "Language")
    }
}
