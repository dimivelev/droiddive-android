package dev.droiddive.android.device

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import dev.droiddive.android.MainActivity
import dev.droiddive.android.control.AgentAccessibilityService
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.SettingsStore
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.service.AgentForegroundService
import dev.droiddive.android.task.TaskState
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.io.File
import java.util.regex.Pattern

/**
 * Prepares the phone as a user would (permissions, accessibility, keys, consent), starts every test
 * from a clean state, and saves a picture and the state when one fails.
 */
class PhoneRule : TestWatcher() {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val device: UiDevice
    lateinit var model: FakeTaskModel
    lateinit var gemini: FakeGemini

    val labPackage: String = InstrumentationRegistry.getInstrumentation().context.packageName
    val state: AgentUiState get() = AgentRuntime.state.value
    val task: TaskState? get() = state.task

    init {
        // Without this flag the test framework switches off every accessibility service, also ours.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    }

    override fun starting(description: Description) {
        val app = context.packageName
        for (permission in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS")) shell("pm grant $app android.permission.$permission")
        shell("appops set $app SYSTEM_ALERT_WINDOW allow")
        // Answers the system's screen sharing question, which looks different on every Android version.
        shell("appops set $app PROJECT_MEDIA allow")
        if (!AgentAccessibilityService.isConnected()) {
            shell("settings delete secure enabled_accessibility_services")
            shell("settings put secure enabled_accessibility_services $app/${AgentAccessibilityService::class.java.name}")
            shell("settings put secure accessibility_enabled 1")
        }
        waitUntil("the accessibility service is connected") { AgentAccessibilityService.isConnected() }

        AgentRuntime.resetForTest()
        shell("am force-stop $labPackage")
        context.getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        model = FakeTaskModel()
        gemini = FakeGemini()
        AgentForegroundService.clientFactoryForTest = gemini::client
        SettingsStore(context).saveApiKey(AppSettings.API_KEY_PREFIX + "-not-a-real-key".repeat(3))
        device.pressHome()
    }

    /** Uses the fake task model unless another [form] is given. */
    fun setUpTaskModel(
        form: EndpointForm = EndpointForm(EndpointPreset.CUSTOM, customUrl = model.address, model = "fake-model"),
        key: String = "fake-key",
    ) {
        val worker = SettingsStore(context).worker
        assertNull(worker.save(form, key))
        assertTrue(worker.giveConsent(worker.consent().token))
    }

    /** Opens the app and presses Go Live. */
    fun goLive() {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        find(By.text("Go Live")).click()
        waitUntil("the session is live") {
            check(state.phase != AgentPhase.ERROR) { "The session failed: ${state.lastError}" }
            state.phase == AgentPhase.LIVE
        }
    }

    /** Scrolls to the task box in the app, as a user would, and starts [goal]. */
    fun typeTask(goal: String) {
        val button = find(By.scrollable(true)).scrollUntil(Direction.DOWN, Until.findObject(By.text("Start task")))
        val top = checkNotNull(button) { "There is no task box" }.visibleBounds.top
        // The box for messages to Gemini is a text field too.
        val box = device.findObjects(By.clazz("android.widget.EditText")).filter { it.visibleBounds.bottom <= top }.maxBy { it.visibleBounds.bottom }
        box.text = goal
        find(By.text("Start task").enabled(true)).click()
    }

    /** Starts a task without the app's own screen, which would hide the phone from the task model. */
    fun startTask(goal: String) {
        device.pressHome()
        waitUntil("the home screen is in front") { AgentAccessibilityService.instance()?.foregroundPackage != context.packageName }
        AgentForegroundService.startTask(context, goal)
    }

    fun find(what: BySelector): UiObject2 = checkNotNull(device.wait(Until.findObject(what), TIMEOUT_MS)) { "Not on the screen: $what" }

    /**
     * Answers an approval on DroidDive's card or on its notification, where Android may write the label in
     * capitals. The label for yes also names the action, such as "Yes, tap Send".
     */
    fun answerCard(yes: Boolean) {
        val label = if (yes) "Yes, .+" else Pattern.quote("No, don’t")
        find(By.text(Pattern.compile(label, Pattern.CASE_INSENSITIVE))).click()
    }

    /** The real screen of the operated app, not what the app under test believes. */
    fun labShows(text: String): Boolean = device.hasObject(By.pkg(labPackage).text(text))

    fun waitUntil(what: String, timeoutMs: Long = TIMEOUT_MS, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Waited $timeoutMs ms, but never: $what. Task: $task")
            Thread.sleep(POLL_MS)
        }
    }

    fun waitForEnd(): TaskState {
        waitUntil("the task ended", TASK_TIMEOUT_MS) { task?.phase?.isTerminal == true }
        return task!!
    }

    fun shell(command: String): String = device.executeShellCommand(command)

    /** Saves the screen as a picture and as a list of controls with the test results. */
    fun savePicture(name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File) ?: return
        folder.mkdirs()
        device.takeScreenshot(File(folder, "$name.png"))
        device.dumpWindowHierarchy(File(folder, "$name.xml"))
    }

    override fun failed(e: Throwable, description: Description) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val name = "${description.testClass.simpleName}-${description.methodName}".replace(Regex("[^A-Za-z0-9.-]+"), "-")
        try {
            savePicture(name)
            File(folder, "$name.txt").writeText(
                buildString {
                    appendLine(e)
                    appendLine(state)
                    model.views.forEachIndexed { i, view -> appendLine("\n==== Request ${i + 1}, picture: ${view.jpeg?.size}\n${view.text}") }
                    appendLine("\n==== Gemini got")
                    gemini.received.takeLast(30).forEach { appendLine(it.toString().take(2_000)) }
                },
            )
        } catch (problem: Exception) {
            Log.w("PhoneRule", "Could not save what happened", problem)
        }
    }

    override fun finished(description: Description) {
        AgentForegroundService.stop(context)
        waitUntil("the session ended") { state.phase == AgentPhase.IDLE || state.phase == AgentPhase.ERROR }
        AgentForegroundService.clientFactoryForTest = null
        model.close()
        gemini.close()
    }

    private companion object {
        const val POLL_MS = 100L
        const val TIMEOUT_MS = 20_000L
        const val TASK_TIMEOUT_MS = 90_000L
    }
}
