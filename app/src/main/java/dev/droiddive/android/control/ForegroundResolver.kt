package dev.droiddive.android.control

enum class WindowKind { APP, KEYBOARD, SYSTEM, OTHER }

/** One on-screen window, copied out of AccessibilityWindowInfo. Bounds are display pixels. */
data class WindowEntry(
    val id: Int,
    val kind: WindowKind,
    val layer: Int,
    val active: Boolean,
    val focused: Boolean,
    val packageName: String?,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
)

/**
 * What is really in front.
 *
 * [surfacePackage] owns the window that currently takes input (an app, or SystemUI while the
 * notification shade is open). [appPackage] owns the top application window. They differ when
 * something covers the app, and safety has to pass for both.
 */
data class ForegroundState(val surfacePackage: String?, val appPackage: String?) {
    val packages: List<String> = listOfNotNull(surfacePackage, appPackage).distinct()
}

/**
 * Where text, keys and scrolling go: the app window in front and a system window over it, such as
 * the open notification shade. The keyboard, the status bar and our own panels do not count.
 */
data class Front(val appWindow: Int?, val systemWindow: Int?, val packageName: String?) {
    /** Without a window id only a known, equal package is good enough. */
    fun isSame(other: Front): Boolean = when {
        appWindow != other.appWindow || systemWindow != other.systemWindow -> false
        appWindow == null -> packageName != null && packageName == other.packageName
        else -> packageName == null || other.packageName == null || packageName == other.packageName
    }
}

/** Pure window rules, kept free of Android types so they can be tested on the JVM. */
object ForegroundResolver {
    /**
     * Resolves the foreground from the live window list. [lastEventPackage] is used only when the
     * window list cannot name an owner, because any toast or keyboard event can set it.
     */
    fun resolve(windows: List<WindowEntry>, ownPackage: String, lastEventPackage: String?): ForegroundState {
        val fallback = lastEventPackage?.takeIf { it.isNotBlank() }
        val topApp = topApp(windows)
        val systemInFront = systemInFront(windows, ownPackage)
        val surfaceWindow = systemInFront ?: topApp
        val surface = if (surfaceWindow == null) fallback else surfaceWindow.packageName.orNull() ?: fallback
        val app = if (topApp == null) null else topApp.packageName.orNull() ?: fallback
        return ForegroundState(surface, app)
    }

    /** [state] names the app when there is no window list. */
    fun front(windows: List<WindowEntry>, state: ForegroundState, ownPackage: String): Front {
        val app = topApp(windows)
        val packageName = if (app == null) state.surfacePackage else app.packageName.orNull()
        return Front(app?.id, systemInFront(windows, ownPackage)?.id, packageName)
    }

    fun topApp(windows: List<WindowEntry>): WindowEntry? {
        val apps = windows.filter { it.kind == WindowKind.APP }
        return apps.filter { it.active || it.focused }.maxByOrNull { it.layer } ?: apps.maxByOrNull { it.layer }
    }

    /** Our own HUD and ink are system-level windows and never count as the surface. */
    private fun systemInFront(windows: List<WindowEntry>, ownPackage: String): WindowEntry? =
        windows
            .filter { it.kind == WindowKind.SYSTEM && (it.active || it.focused) && it.packageName != ownPackage }
            .maxByOrNull { it.layer }

    /** Top application or keyboard window at a point; other kinds do not take part. */
    fun windowAt(windows: List<WindowEntry>, x: Int, y: Int): WindowEntry? =
        windows
            .filter { it.kind == WindowKind.APP || it.kind == WindowKind.KEYBOARD }
            .filter { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
            .maxByOrNull { it.layer }

    /**
     * True when a panel of ours, such as the HUD, would take a touch at this point. Android lists
     * only windows that take touches, so the ink layer should not appear. In case a phone lists it
     * anyway, a window over nearly the whole screen does not count.
     */
    fun ownPanelAt(windows: List<WindowEntry>, ownPackage: String, x: Int, y: Int, screenWidth: Int, screenHeight: Int): Boolean =
        windows.any {
            val area = (it.right - it.left).toLong() * (it.bottom - it.top)
            it.packageName == ownPackage && it.kind != WindowKind.APP &&
                x >= it.left && x < it.right && y >= it.top && y < it.bottom &&
                area * 10 < screenWidth.toLong() * screenHeight * 9
        }

    /** True when Android lists a panel of ours. It does not while the app in front hides other apps' panels. */
    fun ownPanelShown(windows: List<WindowEntry>, ownPackage: String): Boolean =
        windows.any { it.packageName == ownPackage && it.kind != WindowKind.APP && it.right > it.left && it.bottom > it.top }

    /**
     * Where a finger that moves from [start] to [end] can touch down without touching a panel of ours:
     * the first free place on its way. Null if less than a third of the way would be left.
     */
    fun freeStart(
        windows: List<WindowEntry>,
        ownPackage: String,
        start: Pair<Int, Int>,
        end: Pair<Int, Int>,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int>? =
        (0..START_STEPS * 2 / 3)
            .map { step ->
                val x = start.first + (end.first - start.first) * step / START_STEPS
                val y = start.second + (end.second - start.second) * step / START_STEPS
                x to y
            }
            .firstOrNull { (x, y) -> !ownPanelAt(windows, ownPackage, x, y, screenWidth, screenHeight) }

    private const val START_STEPS = 30

    private fun String?.orNull(): String? = this?.takeIf { it.isNotBlank() }
}
