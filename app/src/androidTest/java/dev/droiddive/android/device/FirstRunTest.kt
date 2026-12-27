package dev.droiddive.android.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import dev.droiddive.android.MainActivity
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.SettingsStore
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.service.AgentForegroundService
import dev.droiddive.android.ui.design.DiveColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The first run as a new user sees it, on a phone where only some of what it needs is there. */
@RunWith(AndroidJUnit4::class)
class FirstRunTest {
    @get:Rule
    val phone = PhoneRule()

    private val store get() = SettingsStore(phone.context)

    private fun open() {
        phone.context.startActivity(
            Intent(phone.context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    private fun copy(text: String) =
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val clipboard = phone.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("test", text))
        }

    private fun colorAt(x: Int, y: Int): Int {
        val picture = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return 0
        return picture.getPixel(x, y).also { picture.recycle() }
    }

    @Test
    fun aNewUserPastesAKeyAndHasTheFirstConversation() {
        store.clearApiKey()
        open()
        phone.find(By.text("Say it, and your phone does it"))
        phone.savePicture("first-intro")
        phone.find(By.text("Fill the first blank")).click()
        phone.find(By.text("Get a key from Google"))

        copy("https://aistudio.google.com/apikey")
        phone.find(By.text("I have one. Paste it")).click()
        phone.find(By.text("That is a web address"))
        assertFalse("Something that is no key was saved", store.hasApiKey())

        copy(AppSettings.API_KEY_PREFIX + "-not-a-real-key".repeat(3))
        phone.find(By.text("Paste again")).click()
        phone.find(By.text("Choose what to say first"))
        assertTrue(store.hasApiKey())
        phone.savePicture("first-request")

        phone.find(By.text("Start and share my screen")).click()
        phone.waitUntil("the session is live") { phone.state.phase == AgentPhase.LIVE }
        phone.find(By.textContains("Set a timer for five minutes"))
        phone.savePicture("first-hint")
        AgentForegroundService.sendText(phone.context, "Set a timer for five minutes")
        phone.waitUntil("DroidDive answered") { phone.state.transcripts.any { "All right" in it.text } }
        phone.find(By.text("End session")).click()
        phone.find(By.text("That was your first one"))
        phone.savePicture("first-done")
        assertTrue(store.firstRunDone)

        phone.find(By.text("Ask for something else")).click()
        phone.find(By.text("Start talking"))
    }

    @Test
    fun theOpenBarStaysWhereItIsPulled() {
        store.firstRunDone = true
        phone.goLive()
        phone.device.pressHome()
        phone.waitUntil("the bar is in front") {
            phone.device.hasObject(By.text("Listening")) && !phone.device.hasObject(By.text("Or type a question, or something to do"))
        }
        // Android 11 goes on reporting the old place of a window that moved, so this looks at the screen itself.
        val word = phone.find(By.text("Listening")).visibleBounds
        val mute = phone.find(By.text("Mute")).visibleBounds
        // Just left of Mute, where the bar has its plain color from top to bottom.
        fun isBar(y: Int) = colorAt(mute.left - 15, y) == DiveColor.Blue.toArgb()
        phone.waitUntil("the bar has settled") { isBar(word.centerY()) }
        phone.device.drag(word.centerX(), word.centerY(), word.centerX(), word.centerY() + PULL, 40)
        phone.waitUntil("the bar moved") { isBar(word.centerY() + PULL) && !isBar(word.centerY()) }
        phone.savePicture("bar-pulled")
        assertFalse("The pull opened the menu", phone.device.hasObject(By.text("Fold away")))
        phone.device.click(mute.centerX(), mute.centerY() + PULL)
        phone.waitUntil("the microphone is off") { phone.state.micMuted }
    }

    @Test
    fun aSwitchThatWasTurnedOffIsAskedForAgain() {
        store.firstRunDone = true
        store.setupStarted = true
        val app = phone.context.packageName
        phone.shell("appops set $app SYSTEM_ALERT_WINDOW deny")
        try {
            open()
            phone.find(By.text("Drawing over apps is off again"))
            phone.savePicture("first-overlay-off")
            phone.find(By.text("Open the setting")).click()
            phone.waitUntil("Android's setting is in front") { !phone.device.hasObject(By.text("Drawing over apps is off again")) }
            phone.device.pressBack()
            phone.find(By.text("It is still switched off"))
            assertEquals(AgentPhase.IDLE, phone.state.phase)
        } finally {
            phone.shell("appops set $app SYSTEM_ALERT_WINDOW allow")
        }
        phone.device.pressHome()
        open()
        phone.find(By.text("Start talking"))
    }

    private companion object {
        /** How far the bar is pulled, in pixels. */
        const val PULL = 500
    }
}
