package dev.droiddive.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.droiddive.android.runtime.headline
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState

private const val MAX_TASK_CHARS = 1000

/** Starts a task, shows how it is going, and answers its questions. Shown while a session is live. */
@Composable
fun TaskPanel(
    task: TaskState?,
    draft: String,
    onDraftChange: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onContinue: () -> Unit,
    onAnswer: (requestId: String, text: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainerHigh,
        contentColor = cs.onSurface,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Task", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (task != null) {
                Spacer(Modifier.height(6.dp))
                Text(task.goal, style = MaterialTheme.typography.bodyMedium)
                Text(
                    listOf(task.headline(), task.status.trim()).filter { it.isNotEmpty() }.joinToString(": "),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (task.isActive()) {
                if (task?.phase == TaskPhase.PAUSED) {
                    FilledTonalButton(onClick = onContinue, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("Continue")
                    }
                    Spacer(Modifier.height(8.dp))
                } else {
                    OpenRequest(task, onAnswer)
                }
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Stop task")
                }
            } else {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= MAX_TASK_CHARS) onDraftChange(it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("What should DroidDive do?") },
                    maxLines = 4,
                )
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = onStart,
                    enabled = draft.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text("Start task")
                }
            }
        }
    }
}

@Composable
private fun OpenRequest(task: TaskState?, onAnswer: (String, String) -> Unit) {
    val request = task?.pending
    if (request == null) {
        Text(
            "The task waits while this screen is open. Go to another app to let it continue.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        return
    }
    if (request.kind != RequestKind.QUESTION) {
        Text("Use the card on the floating bar to continue.", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        return
    }
    var answer by rememberSaveable(request.id) { mutableStateOf("") }
    Text(request.prompt, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(
        value = answer,
        onValueChange = { if (it.length <= MAX_TASK_CHARS) answer = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Your answer (no passwords or codes)") },
        maxLines = 4,
    )
    Row(modifier = Modifier.padding(vertical = 8.dp)) {
        FilledTonalButton(
            onClick = { onAnswer(request.id, answer) },
            enabled = answer.isNotBlank(),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text("Send answer")
        }
        Spacer(Modifier.width(8.dp))
    }
}

/** Asked before the first task and whenever the address or model changed. */
@Composable
fun TaskConsentDialog(title: String, text: String, onAgree: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onAgree) { Text("Agree and start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}
