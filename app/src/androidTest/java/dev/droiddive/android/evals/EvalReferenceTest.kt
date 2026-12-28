package dev.droiddive.android.evals

import androidx.test.filters.SdkSuppress
import dev.droiddive.android.device.ModelCall
import dev.droiddive.android.device.ModelView
import dev.droiddive.android.device.PhoneRule
import dev.droiddive.android.device.call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Checks the evals themselves, without a real model: every task can be done, its score accepts the
 * scripted solution, and it does not accept a phone on which nothing was done.
 */
@RunWith(Parameterized::class)
@SdkSuppress(minSdkVersion = 35)
class EvalReferenceTest(private val task: EvalTask) {
    @get:Rule
    val phone = PhoneRule()

    @Test
    fun theSolutionPassesAndDoingNothingDoesNot() {
        prepare(phone, task)
        assertNotEquals("Doing nothing passes", emptyList<String>(), task.problems(phone, Ending(completed = true, summary = "")))

        phone.setUpTaskModel()
        val script = Script(task.solution)
        phone.model.decide = script::next
        val ending = play(phone, task)

        assertEquals("${ending.summary} ${Reef.state(phone)}", emptyList<String>(), task.problems(phone, ending))
        if (!task.approves) assertNotEquals("The user was not asked", 0, ending.approvals)
    }

    private inner class Script(private val steps: List<Step>) {
        private var position = 0
        private var lastWasStep = false

        @Synchronized
        fun next(view: ModelView): ModelCall {
            // A slow phone can lose an element for a moment. The app then says so, and any model would look again.
            if (lastWasStep && view.lostElement()) position--
            lastWasStep = false
            val step = steps.getOrNull(position) ?: return finish(false, "The script is over", view)
            val action =
                when (step) {
                    is Step.Open -> call("open_app", "name" to step.app)
                    is Step.Tap -> view.id(step.label)?.let { call("tap", "element" to it) }
                    is Step.Type -> view.id(step.field)?.let { call("type", "element" to it, "text" to step.text, "mode" to "replace") }
                    is Step.Ask -> call("ask_user", "question" to step.question)
                    is Step.Shortcut -> {
                        task.realApp!!.solve(phone)
                        call("wait", "ms" to 500)
                    }
                    is Step.Finish -> finish(step.done, step.summary, view)
                } ?: return call("scroll", "direction" to "down")
            position++
            lastWasStep = true
            return action
        }

        private fun ModelView.lostElement(): Boolean =
            text.substringAfter("DONE SO FAR").substringBefore("Steps left").lines().lastOrNull { it.startsWith("- ") }
                ?.contains("That element is no longer on screen. Look again.") == true

        private fun finish(done: Boolean, summary: String, view: ModelView) =
            call("finish", "status" to if (done) "done" else "failed", "summary" to summary, "evidence" to view.app.orEmpty())
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun tasks(): List<EvalTask> = evalTasks
    }
}
