package dev.droiddive.android.device

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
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

    /** Opens the app and presses Start talking. */
    fun goLive() {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        find(By.text("Start talking")).click()
        waitUntil("the session is live") {
            check(state.phase != AgentPhase.ERROR) { "The session failed: ${state.lastError}" }
            state.phase == AgentPhase.LIVE
        }
    }

    /** Types [goal] into the box of the app, as a user would, and hands it over as a task. */
    fun typeTask(goal: String) {
        find(By.clazz("android.widget.EditText")).text = goal
        find(By.text("Do it for me").enabled(true)).click()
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

    /**
     * Presses through the touchscreen of the emulator, as a finger does. Android marks such touches while DroidDive's
     * accessibility service is on; those of the test framework go another way and are not marked.
     */
    fun touch(what: UiObject2) {
        val at = what.visibleCenter
        val screen =
            Regex("add device \\d+: (\\S+)([\\s\\S]*?)(?=add device|$)").findAll(shell("su 0 getevent -lp"))
                .mapNotNull { found ->
                    fun most(axis: String) = Regex("$axis\\s.*?max (\\d+)").find(found.groupValues[2])?.groupValues?.get(1)?.toLong()
                    val x = most("ABS_MT_POSITION_X") ?: return@mapNotNull null
                    val y = most("ABS_MT_POSITION_Y") ?: return@mapNotNull null
                    Triple(found.groupValues[1], at.x * x / device.displayWidth, at.y * y / device.displayHeight) to found.groupValues[2]
                }
                .toList()
                // The emulator has one for each display it could have; the first is the phone's own.
                .let { all -> all.firstOrNull { "multi_touch_1\"" in it.second } ?: all.firstOrNull() }
        val (path, x, y) = checkNotNull(screen) { "No touchscreen was found" }.first
        fun send(type: Int, code: Int, value: Long) = shell("su 0 sendevent $path $type $code $value")
        send(3, 0x2f, 0)
        send(3, 0x39, 7)
        send(3, 0x35, x)
        send(3, 0x36, y)
        send(3, 0x3a, 50)
        send(0, 0, 0)
        send(3, 0x39, -1)
        send(0, 0, 0)
    }

    fun shell(command: String): String = device.executeShellCommand(command)

    /** Saves the screen as a picture and as a list of [controls] with the test results. The list takes seconds. */
    fun savePicture(name: String, controls: Boolean = true) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File) ?: return
        folder.mkdirs()
        device.takeScreenshot(File(folder, "$name.png"))
        if (controls) device.dumpWindowHierarchy(File(folder, "$name.xml"))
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
