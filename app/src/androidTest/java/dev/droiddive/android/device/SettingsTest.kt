package dev.droiddive.android.device

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import dev.droiddive.android.MainActivity
import dev.droiddive.android.data.AskFirst
import dev.droiddive.android.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Presses through the settings as a user would, and checks what is stored. */
@RunWith(AndroidJUnit4::class)
class SettingsTest {
    @get:Rule
    val phone = PhoneRule()

    private val store by lazy { SettingsStore(phone.context) }

    @Before
    fun openSettings() {
        store.firstRunDone = true
        phone.context.startActivity(
            Intent(phone.context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        phone.find(By.text("Settings")).click()
        phone.find(By.text("How DroidDive behaves"))
    }

    /** Scrolls down until [words] are there, and waits until the page stands still, as a user would. */
    private fun press(words: String) {
        repeat(8) {
            if (phone.device.wait(Until.hasObject(By.text(words)), 1_000)) return pressStill(words)
            phone.device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.5f)
        }
        pressStill(words)
    }

    private fun pressStill(words: String) {
        var before = phone.find(By.text(words)).visibleBounds
        phone.waitUntil("“$words” stands still") {
            Thread.sleep(STILL_MS)
            val now = phone.device.findObject(By.text(words))?.visibleBounds
            (now == before).also { if (now != null) before = now }
        }
        phone.device.click(before.centerX(), before.centerY())
    }

    @Test
    fun aChangeIsKeptAtOnce() {
        press("Zephyr")
        press("Kore")
        phone.waitUntil("the voice is kept") { store.load().voiceName == "Kore" }
        phone.savePicture("settings-voice")
        phone.device.pressBack()
        phone.find(By.text("Start talking"))
    }

    @Test
    fun bankingAppsNeedASecondYes() {
        press("banking, payment and password apps")
        press("Go into every app")
        phone.find(By.text("Let it into banking apps?"))
        assertTrue("One press was enough", store.load().strictSafety)
        press("Let it in")
        phone.waitUntil("the choice is kept") { !store.load().strictSafety }
    }

    @Test
    fun neverAskingNeedsASecondYes() {
        press("before important steps")
        press("Never")
        phone.find(By.text("Never ask you first?"))
        assertEquals("One press was enough", AskFirst.IMPORTANT, store.load().askFirst)
        press("Never ask me")
        phone.waitUntil("the choice is kept") { store.load().askFirst == AskFirst.NEVER }
    }

    @Test
    fun theSecondAiAsksBeforeItMaySeeTheScreen() {
        press("Set it up")
        press("Use OpenCode Go")
        phone.find(By.text("Save key"))
        assertTrue(store.worker.isChosen())
        phone.savePicture("settings-task-key")
        phone.find(By.clazz("android.widget.EditText")).text = "made-up-key"
        press("Save key")
        phone.find(By.text("Let opencode.ai see your screen?"))
        phone.savePicture("settings-task-question")
        assertFalse("Settings must not agree for the user", store.worker.hasConsent())
        press("Not now")
        phone.find(By.text("Test it"))
        assertFalse("Not now is not a yes", store.worker.hasConsent())
        press("can’t see your screen yet")
        press("Let it see my screen")
        phone.waitUntil("the answer is kept") { store.worker.hasConsent() }
    }

    @Test
    fun theGeminiKeyIsRemovedOnlyAfterAQuestion() {
        press("Your key is saved")
        press("Remove this key")
        phone.find(By.text("Remove the key?"))
        assertTrue(store.hasApiKey())
        press("Remove the key")
        phone.waitUntil("the key is gone") { !store.hasApiKey() }
    }

    private companion object {
        const val STILL_MS = 400L
    }
}
