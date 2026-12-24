package dev.droiddive.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.SettingsValidation
import dev.droiddive.android.data.ThinkingLevel
import kotlin.math.roundToInt

private const val APP_VERSION = "0.1.0-alpha.3"
private const val AI_STUDIO_URL = "https://aistudio.google.com/apikey"

/** Fallback used only if [SettingsValidation.VOICES] is somehow empty. */
private val FALLBACK_VOICES =
    listOf("Zephyr", "Puck", "Charon", "Kore", "Fenrir", "Aoede", "Leda", "Orus")

/** Frame long-side options (px). All lie inside AppSettings.MIN/MAX_FRAME_LONG_SIDE. */
private val FRAME_SIZE_OPTIONS = listOf(768, 1024, 1280)

/**
 * Full-screen Settings UI for DroidDive.
 *
 * Renders directly on the outer [MaterialTheme] (dark premium Material 3) and owns its own
 * status/navigation/IME insets so it can be hosted from any navigation host.
 *
 * State decisions:
 * - All non-sensitive controls are [rememberSaveable], keyed on [settings] so they reset when the
 *   persisted settings change (e.g. after a successful save or an external reload).
 * - The typed API key is held with plain [remember] only: it is never written to saved instance
 *   state, never logged, and is cleared after a successful save or after removing the saved key.
 * - The unexposed `hapticFeedback` (and any other field) is preserved via `settings.copy(...)`
 *   followed by [SettingsValidation.normalize].
 * - Save is disabled while a non-blank key fails [SettingsValidation.isValidApiKeyFormat] or a
 *   connection test runs. It also saves the worker section, and stops if that has an error.
 *   A blank key keeps the saved key (`apiKey = null`), including when [hasApiKey] is true.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    hasApiKey: Boolean,
    onSave: (settings: AppSettings, apiKey: String?) -> Unit,
    onClearApiKey: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val voices = remember { SettingsValidation.VOICES.ifEmpty { FALLBACK_VOICES } }
    val focusManager = LocalFocusManager.current
    val uriHandler = LocalUriHandler.current

    var voiceName by rememberSaveable(settings) {
        mutableStateOf(settings.voiceName.ifBlank { AppSettings.DEFAULT_VOICE })
    }
    var thinkingLevelName by rememberSaveable(settings) {
        mutableStateOf(settings.thinkingLevel.name)
    }
    var screenFps by rememberSaveable(settings) {
        mutableStateOf(
            settings.screenFps.coerceIn(AppSettings.MIN_SCREEN_FPS, AppSettings.MAX_SCREEN_FPS)
        )
    }
    var jpegQuality by rememberSaveable(settings) {
        mutableStateOf(
            settings.jpegQuality.coerceIn(AppSettings.MIN_JPEG_QUALITY, AppSettings.MAX_JPEG_QUALITY)
        )
    }
    var frameSize by rememberSaveable(settings) {
        mutableStateOf(
            settings.maxFrameLongSide.coerceIn(
                AppSettings.MIN_FRAME_LONG_SIDE,
                AppSettings.MAX_FRAME_LONG_SIDE,
            )
        )
    }
    var proactiveVideo by rememberSaveable(settings) { mutableStateOf(settings.proactiveVideo) }
    var strictSafety by rememberSaveable(settings) { mutableStateOf(settings.strictSafety) }
    var customInstructions by rememberSaveable(settings) {
        mutableStateOf(settings.customInstructions.take(AppSettings.MAX_CUSTOM_INSTRUCTIONS))
    }

    // Sensitive input: composition-only state, never saved to the instance-state Bundle.
    var apiKeyText by remember { mutableStateOf("") }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var showRemoveKeyDialog by rememberSaveable { mutableStateOf(false) }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    val worker = rememberWorkerSettingsState()

    val thinkingLevel =
        ThinkingLevel.entries.firstOrNull { it.name == thinkingLevelName } ?: ThinkingLevel.MINIMAL
    val trimmedKey = apiKeyText.trim()
    val keyFormatInvalid =
        trimmedKey.isNotEmpty() && !SettingsValidation.isValidApiKeyFormat(trimmedKey)

    val saveSettings: () -> Unit = {
        if (!keyFormatInvalid && worker.save()) {
            val updatedSettings =
                SettingsValidation.normalize(
                    settings.copy(
                        model = AppSettings.DEFAULT_MODEL,
                        voiceName = voiceName,
                        thinkingLevel = thinkingLevel,
                        screenFps = screenFps,
                        jpegQuality = jpegQuality,
                        maxFrameLongSide = frameSize,
                        proactiveVideo = proactiveVideo,
                        strictSafety = strictSafety,
                        customInstructions =
                            customInstructions.take(AppSettings.MAX_CUSTOM_INSTRUCTIONS),
                    )
                )
            // Blank key => null, which means "keep the currently saved key" (if any).
            onSave(updatedSettings, trimmedKey.takeIf { it.isNotEmpty() })
            apiKeyText = ""
            showKey = false
            voiceMenuExpanded = false
            focusManager.clearFocus()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 2.dp),
            ) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Gemini 4 Live · on-device controls",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Scrollable sections
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1) Gemini Live
            SectionCard(title = "Gemini Live") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Model",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = AppSettings.DEFAULT_MODEL,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "Gemini 4 Live",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = apiKeyText,
                    onValueChange = { apiKeyText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Gemini API key") },
                    placeholder = { Text("AIza…") },
                    singleLine = true,
                    isError = keyFormatInvalid,
                    visualTransformation =
                        if (showKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    trailingIcon = {
                        TextButton(
                            onClick = { showKey = !showKey },
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text(if (showKey) "Hide" else "Show")
                        }
                    },
                    supportingText = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val (statusText, statusColor) = when {
                                keyFormatInvalid ->
                                    "Invalid format. Gemini keys start with \"AIza\" and are 20–200 characters with no spaces." to
                                        MaterialTheme.colorScheme.error
                                trimmedKey.isEmpty() && hasApiKey ->
                                    "API key saved — leave blank to keep it." to
                                        MaterialTheme.colorScheme.primary
                                trimmedKey.isEmpty() ->
                                    "No key saved yet. Paste your Gemini API key to go live." to
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                hasApiKey ->
                                    "A valid new key will replace the saved key when you save." to
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                else ->
                                    "Key format looks good. It will be encrypted when you save." to
                                        MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColor,
                            )
                            Text(
                                text = "Stored encrypted on this device with Android Keystore. Never logged.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )

                if (hasApiKey) {
                    OutlinedButton(
                        onClick = { showRemoveKeyDialog = true },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.error.copy(alpha = 0.45f),
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("Remove saved key")
                    }
                }

                Text(
                    text = "Need a key? Create one at aistudio.google.com/apikey",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            try {
                                uriHandler.openUri(AI_STUDIO_URL)
                            } catch (_: Exception) {
                                // No browser available; the URL remains readable as text.
                            }
                        },
                )

                ExposedDropdownMenuBox(
                    expanded = voiceMenuExpanded,
                    onExpandedChange = { voiceMenuExpanded = it },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = voiceName,
                        onValueChange = {},
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                        readOnly = true,
                        singleLine = true,
                        label = { Text("Voice") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = voiceMenuExpanded,
                            )
                        },
                    )
                    ExposedDropdownMenu(
                        expanded = voiceMenuExpanded,
                        onDismissRequest = { voiceMenuExpanded = false },
                    ) {
                        voices.forEach { voice ->
                            DropdownMenuItem(
                                text = { Text(voice) },
                                onClick = {
                                    voiceName = voice
                                    voiceMenuExpanded = false
                                },
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldLabel("Thinking level")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SelectableChip(
                            label = "MINIMAL",
                            selected = thinkingLevel == ThinkingLevel.MINIMAL,
                            onClick = { thinkingLevelName = ThinkingLevel.MINIMAL.name },
                            modifier = Modifier.weight(1f),
                        )
                        SelectableChip(
                            label = "LOW",
                            selected = thinkingLevel == ThinkingLevel.LOW,
                            onClick = { thinkingLevelName = ThinkingLevel.LOW.name },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SelectableChip(
                            label = "MEDIUM",
                            selected = thinkingLevel == ThinkingLevel.MEDIUM,
                            onClick = { thinkingLevelName = ThinkingLevel.MEDIUM.name },
                            modifier = Modifier.weight(1f),
                        )
                        SelectableChip(
                            label = "HIGH",
                            selected = thinkingLevel == ThinkingLevel.HIGH,
                            onClick = { thinkingLevelName = ThinkingLevel.HIGH.name },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = "Minimal is the default fast mode and gives the lowest latency. Low, Medium and High add background reasoning; tools run asynchronously.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SectionCard(title = "Task model") {
                WorkerSettingsSection(worker)
            }

            // 2) Vision & screen
            SectionCard(title = "Vision & screen") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FieldLabel("Screen frame rate")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SelectableChip(
                            label = "0.5 FPS",
                            selected = screenFps == 0.5f,
                            onClick = { screenFps = 0.5f },
                            modifier = Modifier.weight(1f),
                        )
                        SelectableChip(
                            label = "1.0 FPS",
                            selected = screenFps == 1.0f,
                            onClick = { screenFps = 1.0f },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Battery saver",
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Smoothest allowed",
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FieldLabel("JPEG quality", modifier = Modifier.weight(1f))
                        Text(
                            text = jpegQuality.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = jpegQuality.toFloat(),
                        onValueChange = {
                            jpegQuality = it.roundToInt().coerceIn(
                                AppSettings.MIN_JPEG_QUALITY,
                                AppSettings.MAX_JPEG_QUALITY,
                            )
                        },
                        valueRange =
                            AppSettings.MIN_JPEG_QUALITY.toFloat()..
                                AppSettings.MAX_JPEG_QUALITY.toFloat(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "${AppSettings.MIN_JPEG_QUALITY} · lighter",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "${AppSettings.MAX_JPEG_QUALITY} · sharper",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "Higher quality helps tap accuracy; 70 recommended",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldLabel("Frame size (long side)")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FRAME_SIZE_OPTIONS.forEach { option ->
                            SelectableChip(
                                label = "$option px",
                                selected = frameSize == option,
                                onClick = { frameSize = option },
                                modifier = Modifier.weight(1f),
                                compact = true,
                            )
                        }
                    }
                    Text(
                        text = "Cleaner small text/controls (recommended 1280)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SwitchSettingRow(
                    title = "Proactive video",
                    helper = "Let Gemini speak up when the screen changes (uses more tokens)",
                    checked = proactiveVideo,
                    onCheckedChange = { proactiveVideo = it },
                )

                Text(
                    text = "Android 14+: with Accessibility enabled, screen frames exclude the DroidDive HUD (no flicker). After updating the app, toggle Accessibility off/on once so DroidDive can refresh its capture capability; older Android versions keep the HUD visible in frames.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 3) Safety
            SectionCard(title = "Safety") {
                SwitchSettingRow(
                    title = "Strict safety",
                    helper = "Block banking, payment, password & system-security apps; block typing passwords/card numbers; 24 tool calls per turn",
                    checked = strictSafety,
                    onCheckedChange = { strictSafety = it },
                )

                if (!strictSafety) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = "Strict safety is off. DroidDive may interact with sensitive apps and type sensitive text. Turn it back on unless you have a specific reason.",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        text = "DroidDive still sends screen/audio to Google while live. During a task, your screen goes to the task model instead.",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 4) Custom instructions
            SectionCard(title = "Custom instructions") {
                Text(
                    text = "Optional context and preferences added to every live session.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = customInstructions,
                    onValueChange = {
                        customInstructions = it.take(AppSettings.MAX_CUSTOM_INSTRUCTIONS)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Instructions for Gemini") },
                    placeholder = {
                        Text("Prefer dark mode. My name is… Always reply briefly in Spanish.")
                    },
                    minLines = 4,
                    maxLines = 8,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                    ),
                    supportingText = {
                        Text(
                            text = "${customInstructions.length} / ${AppSettings.MAX_CUSTOM_INSTRUCTIONS}",
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.End,
                        )
                    },
                )
            }

            // 5) About
            SectionCard(title = "About") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Version",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = APP_VERSION,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "DroidDive Android is open source. It connects your phone directly to Gemini 4 Live and to the task model you choose.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Not affiliated with OpenAI, Google or any task model provider. Gemini is a trademark of Google LLC.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(4.dp))
        }

        // Pinned save bar
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (keyFormatInvalid) {
                    Text(
                        text = "Fix the API key format to save.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                worker.error?.let { error ->
                    Text(
                        text = "Task model: $error",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = saveSettings,
                    enabled = !keyFormatInvalid && !worker.testing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(
                        text = "Save changes",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    if (showRemoveKeyDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveKeyDialog = false },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Remove saved API key?") },
            text = {
                Text(
                    "DroidDive won't be able to connect to Gemini Live until you add a key again. " +
                        "The saved key will be deleted from this device."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveKeyDialog = false
                        apiKeyText = ""
                        showKey = false
                        onClearApiKey()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("Remove key")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveKeyDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            content()
        }
    }
}

@Composable
private fun FieldLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        label = {
            Text(
                text = label,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                style = if (compact) {
                    MaterialTheme.typography.labelMedium
                } else {
                    MaterialTheme.typography.labelLarge
                },
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
    )
}

@Composable
internal fun SwitchSettingRow(
    title: String,
    helper: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = helper,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
