package dev.droiddive.android.evals

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.droiddive.android.device.PhoneRule
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * Lets the real task model do every task several times and writes down how it went. A task that goes
 * wrong is a result, not a test failure: only a broken setup fails here. tools/evals/report.py makes
 * the report. Runs only when it is asked for by name; see docs/EVALS.md.
 */
@RunWith(Parameterized::class)
class ModelEvalTest(private val task: EvalTask, private val trial: Int) {
    @get:Rule
    val phone = PhoneRule()

    @Test
    fun run() {
        val id = "${task.id}.$trial"
        prepare(phone, task)
        phone.setUpTaskModel(
            EndpointForm(
                EndpointPreset.CUSTOM,
                customUrl = checkNotNull(arguments.getString("evalRelay")) { "Start the evals with tools/evals/relay.py; see docs/EVALS.md" },
                model = arguments.getString("evalModel") ?: EndpointPreset.OPENCODE_GO.model,
                // The relay sorts its records by this.
                headers = "X-Eval-Trial: $id",
                thinking = EndpointPreset.OPENCODE_GO.defaultThinking,
            ),
            // The relay adds the real key, so that it never reaches the phone or its logs.
            key = "the-relay-has-it",
        )
        val start = SystemClock.elapsedRealtime()
        val ending = play(phone, task)
        val seconds = (SystemClock.elapsedRealtime() - start) / 1000
        val problems = task.problems(phone, ending)
        val folder = File(arguments.getString("additionalTestOutputDir")!!).apply { mkdirs() }
        if (problems.isNotEmpty()) phone.device.takeScreenshot(File(folder, "$id.png"))
        File(folder, "$id.trial.json").writeText(
            JSONObject()
                .put("task", task.id)
                .put("trial", trial)
                .put("problems", JSONArray(problems))
                .put("completed", ending.completed)
                .put("summary", ending.summary)
                .put("steps", phone.task!!.step)
                .put("seconds", seconds)
                .put("approvals", ending.approvals)
                .put("questions", ending.questions)
                .toString(),
        )
    }

    companion object {
        private val arguments: Bundle get() = InstrumentationRegistry.getArguments()

        @JvmStatic
        @Parameterized.Parameters(name = "{0} {1}")
        fun trials(): List<Array<Any>> {
            val only = arguments.getString("evalTasks")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() && it != "all" }.orEmpty()
            val unknown = only - evalTasks.map { it.id }.toSet()
            require(unknown.isEmpty()) { "There is no task $unknown" }
            val tasks = evalTasks.filter { only.isEmpty() || it.id in only }
            val count = arguments.getString("evalTrials")?.toInt() ?: 1
            // Round by round, so that a run that is cut short still covers every task.
            return (1..count).flatMap { trial -> tasks.map { arrayOf(it, trial) } }
        }
    }
}
