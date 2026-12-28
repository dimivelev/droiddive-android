package dev.droiddive.android.capture

/** The parts of a visible window that decide whether a screenshot may be taken. */
data class VisibleWindow(
    val kind: Kind,
    val packageName: String?,
    val activeOrFocused: Boolean,
) {
    enum class Kind { APPLICATION, INPUT_METHOD, SYSTEM }
}

/** Decides from the visible windows whether the screen may be captured in strict-safety mode. */
object CapturePolicy {
    const val SYSTEM_UI = "com.android.systemui"

    /**
     * False when a blocked app is visible anywhere (also beside another app, because the
     * MediaProjection path records the whole display), or when the notification shade, quick
     * settings or lock screen is in front. Status and navigation bars are SystemUI windows too, but
     * they are neither active nor focused, so they do not count.
     */
    fun mayCapture(windows: List<VisibleWindow>, isBlockedPackage: (String) -> Boolean): Boolean =
        blocker(windows, isBlockedPackage) == null

    /** The package that forbids a screenshot now, or null. */
    fun blocker(windows: List<VisibleWindow>, isBlockedPackage: (String) -> Boolean): String? =
        windows.firstOrNull { window ->
            val pkg = window.packageName
            when (window.kind) {
                VisibleWindow.Kind.APPLICATION -> pkg != null && isBlockedPackage(pkg)
                VisibleWindow.Kind.SYSTEM -> pkg == SYSTEM_UI && window.activeOrFocused
                VisibleWindow.Kind.INPUT_METHOD -> false
            }
        }?.packageName
}
