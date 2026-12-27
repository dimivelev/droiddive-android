package dev.droiddive.android.device

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.droiddive.android.look.LookActivity
import dev.droiddive.android.look.LookScenes
import dev.droiddive.android.look.SettingsScenes
import dev.droiddive.android.look.SetupScenes
import dev.droiddive.android.look.TalkLookActivity
import dev.droiddive.android.look.TalkScenes
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Saves a picture of every state of the bar, its cards and drawings, and of the app's own page, drawn by a real Android system. */
@RunWith(AndroidJUnit4::class)
class BarPicturesTest {
    @get:Rule
    val phone = PhoneRule()

    @Test
    fun everyStateCanBeShown() {
        phone.context.startActivity(
            Intent(phone.context, LookActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        LookScenes.all.forEachIndexed { index, scene ->
            val title = By.text("${index + 1} of ${LookScenes.all.size}: ${scene.name}")
            assertTrue("The state ${scene.name} was not shown", phone.device.wait(Until.hasObject(title), 10_000))
            Thread.sleep(SETTLE_MS)
            phone.savePicture("state-%02d-%s".format(index + 1, scene.name))
            phone.find(By.text("Next")).click()
        }
    }

    /** The app's own page, one state after another. */
    @Test
    fun everyPageCanBeShown() {
        (TalkScenes.all + SetupScenes.all + SettingsScenes.all).forEachIndexed { index, scene ->
            phone.context.startActivity(
                Intent(phone.context, TalkLookActivity::class.java)
                    .putExtra(TalkLookActivity.INDEX, index)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            Thread.sleep(SETTLE_MS)
            phone.find(By.pkg(phone.context.packageName).clazz("android.widget.Button"))
            phone.savePicture("page-%02d-%s".format(index + 1, scene.name))
        }
    }

    private companion object {
        /** Longer than every movement of the bar. */
        const val SETTLE_MS = 1_200L
    }
}
