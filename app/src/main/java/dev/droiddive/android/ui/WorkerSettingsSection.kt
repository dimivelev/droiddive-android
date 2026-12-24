package dev.droiddive.android.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.droiddive.android.data.SettingsStore
import dev.droiddive.android.worker.model.CheckOutcome
import dev.droiddive.android.worker.model.CheckResult
import dev.droiddive.android.worker.model.EndpointCheck
import dev.droiddive.android.worker.model.EndpointForm
import dev.droiddive.android.worker.model.EndpointPreset
import dev.droiddive.android.worker.model.ThinkingControl
import dev.droiddive.android.worker.model.ThinkingEvidence
import dev.droiddive.android.worker.model.WorkerSettings
import dev.droiddive.android.worker.model.drawTestPicture
import kotlinx.coroutines.launch

/** The worker form while it is being edited. The typed key is never written to saved state. */
@Stable
class WorkerSettingsState internal constructor(private val settings: WorkerSettings, initial: EndpointForm) {
    var form by mutableStateOf(initial)
        private set
    var key by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var testing by mutableStateOf(false)
        private set
    var testMessage by mutableStateOf<String?>(null)
        private set
    private var version by mutableIntStateOf(0)

    fun edit(changed: EndpointForm) {
        form = changed
        error = null
        testMessage = null
    }

    /** A key typed for one address must not be saved for another. */
    fun editUrl(url: String) {
        edit(form.copy(customUrl = url))
        key = ""
    }

    fun choosePreset(preset: EndpointPreset) {
        if (preset == form.preset) return
        // These options belong to one provider and must not follow to the next.
        edit(EndpointForm(preset, customUrl = form.customUrl))
        key = ""
    }

    fun typeKey(text: String) {
        key = text
        error = null
    }

    /** False, with [error] set, when something must be corrected first. */
    fun save(): Boolean {
        error = settings.save(form, key)
        if (error == null) key = ""
        version++
        return error == null
    }

    fun removeKey() {
        settings.removeKey(form)
        version++
    }

    suspend fun saveAndTest() {
        if (testing || !save()) return
        testing = true
        testMessage = "Testing…"
        try {
            testMessage =
                when (val outcome = settings.check(::drawTestPicture)) {
                    is CheckOutcome.Failed -> "The test was not finished, so nothing was saved. ${outcome.message}"
                    is CheckOutcome.Finished -> null
                }
        } finally {
            testing = false
            version++
        }
    }

    @Composable
    internal fun hasKey(): Boolean = remember(form.preset, form.customUrl, version) { settings.hasKey(form) }

    @Composable
    internal fun result(): CheckResult? = remember(form, version) { settings.checkResult(form) }

    internal companion object {
        fun saver(settings: WorkerSettings): Saver<WorkerSettingsState, Any> =
            listSaver(
                save = {
                    val form = it.form
                    listOf(
                        form.preset.name, form.customUrl, form.model, form.headers, form.extraBody,
                        form.thinking?.name.orEmpty(), form.controlsOnly.toString(),
                    )
                },
                restore = { saved ->
                    WorkerSettingsState(
                        settings,
                        EndpointForm(
                            EndpointPreset.valueOf(saved[0]), saved[1], saved[2], saved[3], saved[4],
                            ThinkingControl.entries.firstOrNull { it.name == saved[5] }, saved[6].toBoolean(),
                        ),
                    )
                },
            )
    }
}

@Composable
internal fun rememberWorkerSettingsState(): WorkerSettingsState {
    val context = LocalContext.current
    val settings = remember(context) { SettingsStore(context).worker }
    return rememberSaveable(saver = WorkerSettingsState.saver(settings)) {
        WorkerSettingsState(settings, settings.form())
    }
}

@Composable
internal fun WorkerSettingsSection(state: WorkerSettingsState) {
    val scope = rememberCoroutineScope()
    val form = state.form
    val hasKey = state.hasKey()
    var showExtras by rememberSaveable { mutableStateOf(form.headers.isNotBlank() || form.extraBody.isNotBlank()) }

    Hint("This model operates the phone during a task. It receives screenshots and the controls on your screen.")
    Choice("Provider", form.preset.label, EndpointPreset.entries, { it.label }, state::choosePreset)
    if (form.preset == EndpointPreset.CUSTOM) {
        OutlinedTextField(
            value = form.customUrl,
            onValueChange = state::editUrl,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Address") },
            placeholder = { Text("https://example.com/v1") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
    } else {
        Hint(form.preset.baseUrl)
    }
    form.preset.note?.let { Hint(it) }
    OutlinedTextField(
        value = form.model,
        onValueChange = { state.edit(form.copy(model = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Model") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    )
    OutlinedTextField(
        value = state.key,
        onValueChange = state::typeKey,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Key") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        supportingText = {
            Text(
                if (hasKey) {
                    "A key is saved for this address. Leave blank to keep it."
                } else {
                    "No key saved for this address. It is stored encrypted and sent only there."
                },
            )
        },
    )
    if (hasKey) {
        TextButton(onClick = state::removeKey, contentPadding = PaddingValues(0.dp)) {
            Text("Remove this key", color = MaterialTheme.colorScheme.error)
        }
    }
    Choice(
        "Thinking",
        form.thinking?.label ?: AUTOMATIC,
        listOf<ThinkingControl?>(null) + form.preset.thinkingCandidates + ThinkingControl.NOT_SENT,
        { it?.label ?: AUTOMATIC },
        { state.edit(form.copy(thinking = it)) },
    )
    TextButton(onClick = { showExtras = !showExtras }, contentPadding = PaddingValues(0.dp)) {
        Text(if (showExtras) "Hide extra options" else "Extra options")
    }
    if (showExtras) {
        OutlinedTextField(
            value = form.headers,
            onValueChange = { state.edit(form.copy(headers = it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Extra headers") },
            placeholder = { Text("Name: value") },
            supportingText = { Text("One per line. Not stored as secrets, so never put a key here.") },
            minLines = 2,
        )
        OutlinedTextField(
            value = form.extraBody,
            onValueChange = { state.edit(form.copy(extraBody = it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Extra body fields") },
            placeholder = { Text("{\"top_p\": 0.9}") },
            supportingText = { Text("A JSON object.") },
            minLines = 2,
        )
    }

    OutlinedButton(
        onClick = { scope.launch { state.saveAndTest() } },
        enabled = !state.testing && (hasKey || state.key.isNotBlank()),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Save and test connection")
    }
    Hint(
        "The test makes up to ${EndpointCheck.MAX_REQUESTS} small requests, which your provider may bill. " +
            "It sends a test picture, never your screen.",
    )
    val result = state.result()
    (state.testMessage ?: result?.let(::describe))?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
    if (form.controlsOnly || result?.readsImages == false) {
        SwitchSettingRow(
            title = "Controls only",
            helper = "Send no screenshots, for a model that cannot read them. Weaker: no games, canvases or unlabelled buttons. Takes full effect in the next live session.",
            checked = form.controlsOnly,
            onCheckedChange = { state.edit(form.copy(controlsOnly = it)) },
        )
    }
}

private const val AUTOMATIC = "Automatic"

private fun describe(result: CheckResult): String {
    if (!result.callsTools) return "Last test: this model did not return a usable tool call, so it cannot control the phone."
    val image =
        if (result.readsImages) "It answers, reads pictures and calls tools." else "It answers and calls tools, but cannot read pictures."
    val thinking =
        when (result.evidence) {
            ThinkingEvidence.CONFIRMED_OFF -> "Thinking is off."
            ThinkingEvidence.LOW_ACCEPTED -> "Low thinking is accepted."
            ThinkingEvidence.NOT_CONFIRMED -> "Could not confirm that thinking is off, so steps may be slow."
            ThinkingEvidence.NONE_ACCEPTED -> "No thinking setting was accepted, so steps may be slow."
        }
    return "Last test: $image $thinking"
}

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Choice(label: String, value: String, options: List<T>, name: (T) -> String, onChoose: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(name(option)) },
                    onClick = {
                        expanded = false
                        onChoose(option)
                    },
                )
            }
        }
    }
}
