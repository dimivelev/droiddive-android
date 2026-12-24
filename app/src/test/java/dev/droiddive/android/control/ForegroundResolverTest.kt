package dev.droiddive.android.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ForegroundResolverTest {
    private val own = "dev.droiddive.android"
    private val systemUi = "com.android.systemui"
    private val bank = "com.example.bank"
    private val policy = SafetyPolicy()

    private fun window(
        id: Int,
        kind: WindowKind,
        pkg: String?,
        layer: Int,
        active: Boolean = false,
        left: Int = 0,
        right: Int = 1000,
        top: Int = 0,
    ) = WindowEntry(id, kind, layer, active, active, pkg, left, top, right, 1000)

    private fun resolve(vararg windows: WindowEntry, last: String? = null) =
        ForegroundResolver.resolve(windows.toList(), own, last)

    private fun denied(state: ForegroundState) = policy.checkForeground(state, "tap") is SafetyPolicy.Decision.Deny

    @Test
    fun keyboardAndToastEventsDoNotChangeTheApp() {
        val state = resolve(
            window(1, WindowKind.APP, "com.notes", 1, active = true),
            window(2, WindowKind.KEYBOARD, "com.keyboard", 5),
            window(3, WindowKind.SYSTEM, systemUi, 9),
            last = systemUi,
        )
        assertEquals(ForegroundState("com.notes", "com.notes"), state)
        assertTrue(!denied(state))
    }

    @Test
    fun bankUnderTheKeyboardStaysDenied() {
        assertTrue(
            denied(
                resolve(
                    window(1, WindowKind.APP, bank, 1, active = true),
                    window(2, WindowKind.KEYBOARD, "com.keyboard", 5),
                    last = "com.keyboard",
                ),
            ),
        )
    }

    @Test
    fun openShadeIsDeniedButBackAndHomeWork() {
        val state = resolve(
            window(1, WindowKind.APP, "com.notes", 1),
            window(2, WindowKind.SYSTEM, systemUi, 9, active = true),
        )
        assertEquals(systemUi, state.surfacePackage)
        assertTrue(denied(state))
        assertEquals(SafetyPolicy.Decision.Allow, policy.checkKey(state, "back"))
        assertEquals(SafetyPolicy.Decision.Allow, policy.checkKey(state, "home"))
        assertTrue(policy.checkKey(state, "recents") is SafetyPolicy.Decision.Deny)
        assertTrue(policy.checkKey(state, "enter") is SafetyPolicy.Decision.Deny)
    }

    @Test
    fun bankUnderAnotherSurfaceIsDenied() {
        val relaxedSurface = ForegroundState("com.overlay", bank)
        assertTrue(denied(relaxedSurface))
    }

    @Test
    fun ownOverlayIsNeverTheSurface() {
        val state = resolve(
            window(1, WindowKind.APP, "com.notes", 1),
            window(2, WindowKind.SYSTEM, own, 9, active = true),
        )
        assertEquals("com.notes", state.surfacePackage)
    }

    @Test
    fun unreadableWindowsFallBackToTheLastEventThenDeny() {
        assertTrue(denied(resolve(window(1, WindowKind.APP, null, 1, active = true), last = bank)))
        assertTrue(denied(resolve(window(1, WindowKind.APP, null, 1, active = true))))
        assertTrue(denied(resolve()))
        assertEquals(
            SafetyPolicy.Decision.Allow,
            SafetyPolicy(strict = false).checkForeground(resolve(), "tap"),
        )
    }

    @Test
    fun windowAtFindsTheOtherHalfOfASplitScreen() {
        val windows = listOf(
            window(1, WindowKind.APP, "com.notes", 1, active = true, right = 500),
            window(2, WindowKind.APP, bank, 1, left = 500),
            window(3, WindowKind.KEYBOARD, "com.keyboard", 5, top = 700),
            window(4, WindowKind.SYSTEM, systemUi, 9),
        )
        assertEquals(1, ForegroundResolver.windowAt(windows, 100, 100)?.id)
        assertEquals(2, ForegroundResolver.windowAt(windows, 700, 100)?.id)
        assertEquals(3, ForegroundResolver.windowAt(windows, 700, 800)?.id)
        assertNull(ForegroundResolver.windowAt(windows, 2000, 100))
    }

    @Test
    fun cardNumberCannotBeAddedInPieces() {
        val card = "4111 1111 1111 1111"
        assertTrue(policy.checkCombinedText("4111 1111", card) is SafetyPolicy.Decision.Deny)
        assertEquals(SafetyPolicy.Decision.Allow, policy.checkCombinedText(card, "$card, thanks"))
        assertEquals(SafetyPolicy.Decision.Allow, policy.checkCombinedText("Hello", "Hello Bob"))
    }

    @Test
    fun ownPanelTakesTouchesButInkAndAppsDoNot() {
        fun at(kind: WindowKind, pkg: String, bottom: Int) = ForegroundResolver.ownPanelAt(
            listOf(WindowEntry(1, kind, 5, false, false, pkg, 0, 0, 1000, bottom)), "own.app", 500, 100, 1000, 2000,
        )
        assertTrue(at(WindowKind.SYSTEM, "own.app", 300))
        assertFalse(at(WindowKind.SYSTEM, "own.app", 90))
        assertFalse(at(WindowKind.SYSTEM, "own.app", 2000))
        assertFalse(at(WindowKind.APP, "own.app", 300))
        assertFalse(at(WindowKind.SYSTEM, "com.android.systemui", 300))
    }

    @Test
    fun frontIsTheAppWindowAndAnOpenShade() {
        fun front(vararg windows: WindowEntry, last: String? = null) =
            ForegroundResolver.front(windows.toList(), resolve(*windows, last = last), own)
        val notes = window(1, WindowKind.APP, "com.notes", 1, active = true)
        val seen = front(notes)
        assertTrue(seen.isSame(front(notes, window(2, WindowKind.KEYBOARD, "com.keyboard", 5, active = true))))
        assertTrue(seen.isSame(front(notes, window(3, WindowKind.SYSTEM, own, 6, active = true))))
        assertTrue(seen.isSame(front(notes, window(4, WindowKind.SYSTEM, systemUi, 7))))
        assertTrue(seen.isSame(front(notes.copy(packageName = null), last = "com.toast")))
        assertFalse(seen.isSame(front(notes, window(4, WindowKind.SYSTEM, systemUi, 7, active = true))))
        assertFalse(seen.isSame(front(notes.copy(id = 9))))
        // Without a window list only a known package counts.
        assertFalse(seen.isSame(front(last = "com.notes")))
        assertTrue(front(last = "com.notes").isSame(front(last = "com.notes")))
        assertFalse(front().isSame(front()))
    }
}
