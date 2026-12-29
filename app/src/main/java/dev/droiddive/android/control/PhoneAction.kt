package dev.droiddive.android.control

/** One thing to do to the phone. Coordinates are 0..1000. */
sealed interface PhoneAction {
    data class Tap(val x: Int, val y: Int) : PhoneAction

    data class LongPress(val x: Int, val y: Int, val durationMs: Long = 700L) : PhoneAction

    data class TapElement(val observationId: String, val elementId: String, val longPress: Boolean = false) : PhoneAction

    data class TapText(val text: String, val exact: Boolean, val index: Int) : PhoneAction

    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Long = 350L) : PhoneAction

    /** [direction] is where the finger moves, as in [ScreenController.scroll]. */
    data class Scroll(val direction: String, val distance: Int = 500, val x: Int? = null, val y: Int? = null) : PhoneAction

    /** Types into [field], or into the field that has the focus when it is null. */
    data class Type(
        val text: String,
        val submit: Boolean,
        val replace: Boolean,
        val field: TapElement? = null,
    ) : PhoneAction

    data class PressKey(val key: String) : PhoneAction

    data class OpenApp(val query: String) : PhoneAction

    data class OpenUrl(val url: String) : PhoneAction
}

/** The live screen as plain data, read in one go. */
class ScreenFacts(
    val foreground: ForegroundState,
    val windows: List<WindowEntry>,
    val snapshot: UiSnapshot,
    val geometry: ScreenController.ScreenGeometry,
    val tapTolerancePx: Int,
    val passwordFocused: Boolean,
)

/** Read access for the gate. Nothing it returns is sent to a model, except the texts that a task reads from a list. */
interface ScreenReader {
    val ownPackage: String

    /** Null when the accessibility service is not available. */
    suspend fun read(): ScreenFacts?

    /** What is in front right now, for a check just before an effect. Null when it is unknown. */
    fun front(): Front?

    /** An element of an earlier get_ui_tree result; null when it is unknown or too old. */
    fun signature(observationId: String, elementId: String): ElementSignature?

    fun appName(packageName: String): String
}
