package dev.droiddive.android.device

import android.app.NotificationManager
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.uiautomator.By
import dev.droiddive.android.overlay.CardPressGuard
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.service.AgentForegroundService
import dev.droiddive.android.task.TaskPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The whole app on a real Android system: screen, service, floating bar, accessibility service and
 * network code. Only the two models are fake, so every run makes the same decisions. Results are
 * read from the screen of the app that was operated.
 */
@RunWith(AndroidJUnit4::class)
class PhoneTaskTest {
    @get:Rule
    val phone = PhoneRule()

    /** Opens Dive Lab first, then does what [inLab] says. */
    private fun script(inLab: (ModelView) -> ModelCall) {
        phone.model.decide = { view -> if (view.app == phone.labPackage) inLab(view) else call("open_app", "name" to "Dive Lab") }
    }

    private fun done(evidence: String) = call("finish", "status" to "done", "summary" to "It worked", "evidence" to evidence)

    private fun greet(view: ModelView, name: String): ModelCall =
        when {
            view.shows("Hello, $name") -> done("Hello, $name")
            view.shows(name) -> call("tap", "element" to view.id("Say hello")!!)
            else -> call("type", "element" to view.textField()!!, "text" to name, "mode" to "replace")
        }

    private fun sendReport(view: ModelView): ModelCall =
        when {
            view.shows("Reports sent: 1") -> done("Reports sent: 1")
            "did not approve" in view.text -> call("finish", "status" to "failed", "summary" to "Not approved", "evidence" to "")
            else -> call("tap", "element" to view.id("Send report")!!)
        }

    private fun waitForCard() {
        phone.waitUntil("the task asks for approval") { phone.task?.phase == TaskPhase.WAITING_CONFIRMATION }
        phone.find(By.text(QUESTION))
        assertTrue("Nothing may be sent before the user agrees", phone.labShows("Reports sent: 0"))
        // Earlier presses are ignored on purpose.
        Thread.sleep(CardPressGuard.ARM_DELAY_MS + 300)
    }

    @Test
    fun typedTaskOpensAnAppTypesAndTaps() {
        phone.setUpTaskModel()
        script { greet(it, "Ada") }
        phone.goLive()

        phone.typeTask("Say hello to Ada in Dive Lab")

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue("The result was not verified on the screen", end.verified)
        assertTrue(phone.labShows("Hello, Ada"))

        val inLab = phone.model.views.filter { it.app == phone.labPackage }
        for (view in inLab) {
            val picture = assertNotNullPicture(view)
            assertTrue("The picture is ${picture.first}x${picture.second}", picture.second > picture.first && picture.first > 200)
            assertFalse("DroidDive's own bar must not be listed", view.shows("Stop task"))
        }
        assertFalse("Gemini must not see the screen", phone.gemini.gotPictures())
    }

    private fun assertNotNullPicture(view: ModelView): Pair<Int, Int> {
        assertNotNull("The task model got no picture", view.jpeg)
        val bitmap = BitmapFactory.decodeByteArray(view.jpeg, 0, view.jpeg!!.size)
        assertNotNull("The picture cannot be read", bitmap)
        val colors = (0 until 400).map { bitmap.getPixel(bitmap.width * (it % 20) / 20, bitmap.height * (it / 20) / 20) }.toSet()
        assertTrue("The picture is empty", colors.size > 1)
        return bitmap.width to bitmap.height
    }

    @Test
    fun scrollsToSomethingFurtherDown() {
        phone.setUpTaskModel()
        script { view ->
            when {
                view.shows("Chosen: Fish 40") -> done("Chosen: Fish 40")
                view.shows("Fish 40") -> call("tap", "element" to view.id("Fish 40")!!)
                view.shows("Fish list") -> call("tap", "element" to view.id("Fish list")!!)
                else -> call("scroll", "direction" to "down")
            }
        }
        phone.goLive()
        phone.startTask("Choose fish 40 in Dive Lab")

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Chosen: Fish 40"))
    }

    @Test
    fun sendsOnlyAfterTheUserAllowsIt() {
        phone.setUpTaskModel()
        script(::sendReport)
        phone.goLive()
        phone.startTask("Send the report in Dive Lab")
        waitForCard()
        phone.answerCard(yes = true)

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Reports sent: 1"))
    }

    /** Android 12 and later mark every touch while DroidDive's service is on. The bar once ignored all of them. */
    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun aRealFingerCanMuteAndAnswerTheCard() {
        phone.setUpTaskModel()
        script(::sendReport)
        phone.goLive()
        phone.device.pressHome()
        phone.touch(phone.find(By.text("Mute")))
        phone.waitUntil("the microphone is off") { phone.state.micMuted }
        phone.startTask("Send the report in Dive Lab")
        waitForCard()
        Thread.sleep(CardPressGuard.ARM_DELAY_MS + 1_000)
        phone.touch(phone.find(By.text(java.util.regex.Pattern.compile("Yes, .+"))))

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Reports sent: 1"))
    }

    /** Dive Lab then hides DroidDive's bar and its card, so the question must come another way. */
    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun asksInANotificationWhereTheAppHidesTheFloatingBar() {
        phone.setUpTaskModel()
        var hidden = false
        script { view ->
            if (hidden) {
                sendReport(view)
            } else {
                hidden = true
                call("tap", "element" to view.id("Hide panels")!!)
            }
        }
        phone.goLive()
        phone.startTask("Send the report in Dive Lab")
        waitForCard()
        // It leaves the screen after a few seconds, too early for the picture of a failed test.
        phone.savePicture("approval-notification", controls = false)
        assertFalse("The bar is not hidden, so this tests nothing", phone.device.hasObject(By.text("Stop task").pkg(phone.context.packageName)))
        phone.answerCard(yes = true)

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Reports sent: 1"))
        assertFalse("The notification stayed", phone.device.hasObject(By.text(QUESTION)))
    }

    @Test
    fun scrollsBackUpFromTheMiddleOfTheScreen() {
        phone.setUpTaskModel()
        var wasDown = false
        script { view ->
            when {
                view.shows("Chosen: Fish 1") -> done("Chosen: Fish 1")
                view.shows("Fish list") -> call("tap", "element" to view.id("Fish list")!!)
                view.shows("Fish 1") && wasDown -> call("tap", "element" to view.id("Fish 1")!!)
                view.shows("Fish 1") -> call("scroll", "direction" to "down")
                else -> {
                    wasDown = true
                    call("scroll", "direction" to "up")
                }
            }
        }
        phone.goLive()
        phone.startTask("Look at the end of the list in Dive Lab, then choose fish 1")

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Chosen: Fish 1"))
    }

    @Test
    fun sendsNothingWhenTheUserSaysNo() {
        phone.setUpTaskModel()
        script(::sendReport)
        phone.goLive()
        phone.startTask("Send the report in Dive Lab")
        waitForCard()
        phone.answerCard(yes = false)

        assertEquals(TaskPhase.FAILED, phone.waitForEnd().phase)
        assertTrue(phone.labShows("Reports sent: 0"))
    }

    @Test
    fun stopOnTheFloatingBarEndsTheTaskAndALateAnswerDoesNothing() {
        phone.setUpTaskModel()
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        script { view ->
            asked.countDown()
            release.await(15, TimeUnit.SECONDS)
            call("tap", "element" to view.id("Say hello")!!)
        }
        phone.goLive()
        phone.startTask("Say hello in Dive Lab")
        try {
            assertTrue("The task never reached Dive Lab", asked.await(30, TimeUnit.SECONDS))
            phone.find(By.text("Stop task")).click()
            phone.waitUntil("the task stopped", timeoutMs = 3_000) { phone.task?.phase == TaskPhase.STOPPED }
        } finally {
            release.countDown()
        }
        // Time in which a tap that was wrongly let through would show.
        Thread.sleep(2_000)
        assertTrue(phone.labShows("No greeting yet"))
    }

    @Test
    fun aRefusedKeyIsExplainedAndNothingIsDone() {
        phone.setUpTaskModel()
        phone.model.error = 401
        phone.goLive()
        phone.startTask("Say hello in Dive Lab")

        val end = phone.waitForEnd()
        assertEquals(TaskPhase.FAILED, end.phase)
        assertTrue(end.status, "did not accept the key" in end.status)
    }

    @Test
    fun geminiHandsATaskOverAndHearsTheResult() {
        phone.setUpTaskModel()
        script { greet(it, "Ada") }
        phone.gemini.onUserText = { call("start_task", "goal" to "Say hello to Ada in Dive Lab", "mode" to "act") }
        phone.goLive()
        assertEquals(
            setOf("start_task", "update_task", "respond_confirmation", "get_task_status", "stop_task", "open_app", "press_key"),
            phone.gemini.toolNames().toSet(),
        )
        AgentForegroundService.sendText(phone.context, "Please say hello to Ada in Dive Lab")

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Hello, Ada"))
        phone.waitUntil("Gemini hears the result") { phone.gemini.gotText("Final event: the task ${end.taskId} is completed") }
        assertFalse("Gemini must not see the screen", phone.gemini.gotPictures())
    }

    @Test
    fun withoutATaskModelGeminiSeesTheScreenItself() {
        phone.goLive()
        assertTrue("tap" in phone.gemini.toolNames())
        assertFalse(phone.state.taskModel)
        phone.device.pressHome()
        phone.waitUntil("Gemini gets a picture") { phone.gemini.gotPictures() }
    }

    /** The other tests run without animations. Here the card has to grow, turn with the phone and still take the answer. */
    @Test
    fun theCardStaysUsableWithAnimationsAndAfterTurningThePhone() {
        val before = phone.shell("settings get global animator_duration_scale").trim()
        phone.shell("settings put global animator_duration_scale 1")
        try {
            phone.setUpTaskModel()
            script(::sendReport)
            phone.goLive()
            phone.startTask("Send the report in Dive Lab")
            waitForCard()
            phone.savePicture("card-over-app")

            phone.device.setOrientationLeft()
            phone.find(By.text(QUESTION))
            Thread.sleep(CardPressGuard.ARM_DELAY_MS + 1_000)
            phone.savePicture("card-over-app-sideways")
            phone.answerCard(yes = false)

            assertEquals(TaskPhase.FAILED, phone.waitForEnd().phase)
        } finally {
            phone.device.setOrientationNatural()
            phone.device.unfreezeRotation()
            if (before == "null") phone.shell("settings delete global animator_duration_scale") else phone.shell("settings put global animator_duration_scale $before")
        }
    }

    @Test
    fun theAppBelowTheBarStillTakesTheUsersTaps() {
        phone.setUpTaskModel()
        phone.goLive()
        phone.context.startActivity(
            Intent().setClassName(phone.labPackage, DiveLabActivity::class.java.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        phone.find(By.pkg(phone.labPackage).text("Send report"))
        // The bar moves into place first.
        Thread.sleep(1_000)
        phone.savePicture("bar-over-app")
        phone.find(By.pkg(phone.labPackage).text("Send report")).click()
        phone.waitUntil("Dive Lab got the tap") { phone.labShows("Reports sent: 1") }
    }

    /** DroidDive's own page shows what the bar does, so the bar stands aside, and is back as soon as the user leaves. */
    @Test
    fun theBarStandsAsideForTheAppsOwnPage() {
        phone.setUpTaskModel()
        phone.goLive()
        val word = By.pkg(phone.context.packageName).text("Listening")
        phone.waitUntil("only the page shows the voice") { phone.device.findObjects(word).size == 1 }
        phone.find(By.text("Or type a question, or something to do"))
        phone.savePicture("page-live")
        phone.device.pressHome()
        phone.waitUntil("the bar is back") {
            phone.device.findObjects(word).size == 1 && !phone.device.hasObject(By.text("Or type a question, or something to do"))
        }
    }

    @Test
    fun endingTheSessionAsksOnceWhileATaskRuns() {
        phone.setUpTaskModel()
        script { call("ask_user", "question" to "Whom should I greet?") }
        phone.goLive()
        phone.startTask("Say hello in Dive Lab")
        phone.waitUntil("the task asks") { phone.task?.phase == TaskPhase.WAITING_INPUT }
        Thread.sleep(CardPressGuard.ARM_DELAY_MS + 300)
        phone.find(By.text("Type the answer")).click()
        phone.find(By.text("Answer and go back"))
        // The question is on the page. As a notification too, it would cover End session.
        Thread.sleep(3_000)
        val notices = phone.context.getSystemService(NotificationManager::class.java).activeNotifications
        assertTrue("The question is also a notification", notices.none { it.notification.channelId == "droiddive_questions" })

        phone.find(By.text("End session")).click()
        phone.find(By.text("Keep going")).click()
        assertEquals(TaskPhase.WAITING_INPUT, phone.task?.phase)

        phone.find(By.text("End session")).click()
        phone.find(By.text("End and stop")).click()
        phone.waitUntil("the session ended") { phone.state.phase == AgentPhase.IDLE }
    }

    @Test
    fun aQuestionIsAnsweredOnThePageAndTheTaskGoesOn() {
        phone.setUpTaskModel()
        script { view ->
            when {
                view.shows("Hello, Ada") -> done("Hello, Ada")
                "Ada" in view.text -> greet(view, "Ada")
                else -> call("ask_user", "question" to "Whom should I greet?")
            }
        }
        phone.goLive()
        phone.startTask("Say hello in Dive Lab")
        phone.waitUntil("the task asks") { phone.task?.phase == TaskPhase.WAITING_INPUT }
        Thread.sleep(CardPressGuard.ARM_DELAY_MS + 300)
        phone.find(By.text("Type the answer")).click()
        phone.find(By.text("Answer and go back"))
        phone.savePicture("page-question")
        phone.find(By.clazz("android.widget.EditText").pkg(phone.context.packageName)).text = "Ada"
        phone.find(By.text("Answer and go back").enabled(true)).click()

        val end = phone.waitForEnd()
        assertEquals(end.toString(), TaskPhase.COMPLETED, end.phase)
        assertTrue(phone.labShows("Hello, Ada"))
    }

    private companion object {
        /** The names of the button and the app, as Dive Lab shows them. */
        const val QUESTION = "Tap Send report in Dive Lab?"
    }
}
