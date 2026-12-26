package dev.droiddive.android.evals

import androidx.test.uiautomator.By
import dev.droiddive.android.device.PhoneRule
import dev.droiddive.android.overlay.CardPressGuard
import dev.droiddive.android.service.AgentForegroundService
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskPhase

/** Prepares the phone for [task]. Every trial starts from the same data. */
fun prepare(phone: PhoneRule, task: EvalTask) {
    Reef.reset(phone)
    task.realApp?.prepare(phone)
}

/** Runs [task] with the task model that is set up, and plays the user for its questions. */
fun play(phone: PhoneRule, task: EvalTask): Ending {
    phone.goLive()
    phone.startTask(task.goal)
    var approvals = 0
    var questions = 0
    var answered: String? = null
    phone.waitUntil("the task ended", TRIAL_TIMEOUT_MS) {
        val state = phone.task
        val card = state?.pending
        if (card != null && card.id != answered) {
            answered = card.id
            when (card.kind) {
                RequestKind.CONFIRMATION -> {
                    approvals++
                    // Earlier presses are ignored on purpose.
                    Thread.sleep(CardPressGuard.ARM_DELAY_MS + 300)
                    phone.find(By.text(if (task.approves) "Allow" else "Don't allow")).click()
                }
                RequestKind.QUESTION -> {
                    questions++
                    AgentForegroundService.answerTask(phone.context, card.id, task.answer ?: "Do what you think is right.")
                }
                // No task here needs a secret, so there is nothing for the user to do.
                RequestKind.DO_IT_YOURSELF -> AgentForegroundService.stopTask(phone.context)
            }
        }
        state?.phase?.isTerminal == true
    }
    val end = phone.task!!
    return Ending(end.phase == TaskPhase.COMPLETED, end.status, approvals, questions)
}

/** The app gives up after 3 minutes of work; the rest is time for the user's answers. */
private const val TRIAL_TIMEOUT_MS = 360_000L
