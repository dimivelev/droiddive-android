package dev.droiddive.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState

/**
 * DroidDive Home / mission control.
 *
 * Layout (top to bottom): brand bar, optional first-run welcome card, optional error banner,
 * phase orb + status copy, primary control (Go Live or Mute + End Session), guidance note,
 * "Before you go live" checklist, live transcript, inline text prompt while live, privacy note.
 * The whole column scrolls on small screens and respects system bars and the IME.
 */
@Composable
fun HomeScreen(
    state: AgentUiState,
    settings: AppSettings,
    hasApiKey: Boolean,
    micGranted: Boolean,
    accessibilityEnabled: Boolean,
    overlayGranted: Boolean,
    highlightMissing: Boolean,
    guidance: String?,
    onGoLive: () -> Unit,
    onStop: () -> Unit,
    onToggleMute: () -> Unit,
    onSendText: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onGrantMic: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onDismissError: () -> Unit,
    taskPanel: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val active = state.phase.isSessionActive()
    val allReady = hasApiKey && micGranted && accessibilityEnabled && overlayGranted
    var welcomeDismissed by rememberSaveable { mutableStateOf(false) }
    val showWelcome = !hasApiKey && !welcomeDismissed

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(cs.background, cs.surfaceContainerLowest))),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth(),
            ) {
                Spacer(Modifier.height(6.dp))
                HomeTopBar(onOpenSettings = onOpenSettings)
                Spacer(Modifier.height(10.dp))

                if (showWelcome) {
                    WelcomeCard(
                        onAddApiKey = onOpenSettings,
                        onDismiss = { welcomeDismissed = true },
                    )
                    Spacer(Modifier.height(12.dp))
                }

                val error = state.lastError
                if (error != null) {
                    ErrorBanner(message = error, onDismiss = onDismissError)
                    Spacer(Modifier.height(12.dp))
                }

                HeroSection(state = state, settings = settings)
                Spacer(Modifier.height(14.dp))

                ControlBar(
                    phase = state.phase,
                    micMuted = state.micMuted,
                    hasApiKey = hasApiKey,
                    allReady = allReady,
                    onGoLive = onGoLive,
                    onStop = onStop,
                    onToggleMute = onToggleMute,
                    interruptMode = state.isSpeakingInterrupt(),
                )

                if (guidance != null) {
                    Spacer(Modifier.height(10.dp))
                    GuidanceNote(message = guidance)
                }

                Spacer(Modifier.height(20.dp))
                PrerequisiteCard(
                    hasApiKey = hasApiKey,
                    micGranted = micGranted,
                    accessibilityEnabled = accessibilityEnabled,
                    overlayGranted = overlayGranted,
                    highlightMissing = highlightMissing,
                    onOpenSettings = onOpenSettings,
                    onGrantMic = onGrantMic,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                )

                Spacer(Modifier.height(16.dp))
                TranscriptCard(
                    transcripts = state.transcripts,
                    activeTool = state.activeTool,
                    isActive = active,
                )
                if (active) {
                    Spacer(Modifier.height(10.dp))
                    PromptInput(onSend = onSendText)
                    Spacer(Modifier.height(16.dp))
                    taskPanel()
                }

                Spacer(Modifier.height(16.dp))
                PrivacyFootnote()
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun HomeTopBar(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark(size = 36.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "DroidDive",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.4).sp,
                    color = cs.onSurface,
                )
                Spacer(Modifier.width(8.dp))
                StatusPill(text = "BETA", color = cs.primary)
            }
            Text(
                text = "ANDROID",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 2.2.sp,
                color = cs.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            onClick = onOpenSettings,
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = cs.surfaceContainerHigh,
            contentColor = cs.onSurface,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Settings",
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun HeroSection(
    state: AgentUiState,
    settings: AppSettings,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val title: String
    val hint: String
    when (state.phase) {
        AgentPhase.IDLE -> {
            if (state.transcripts.isNotEmpty()) {
                title = "Session ended"
                hint = "Tap Go Live to start a new session"
            } else {
                title = "Ready when you are"
                hint = "Tap Go Live to start"
            }
        }
        AgentPhase.CONNECTING -> {
            title = if (state.voiceLost) "Voice reconnecting…" else "Connecting to Gemini…"
            hint = if (state.voiceLost) "Gemini cannot hear you right now" else "Setting up audio, screen and tools"
        }
        AgentPhase.LIVE -> {
            if (state.micMuted) {
                title = "Live — microphone muted"
                hint = "Tap the mic button to unmute, or type below"
            } else {
                title = "Live — just talk"
                hint = if (state.taskModel) "Listening… Gemini does not see your screen" else listeningHint(state.framesSent)
            }
        }
        AgentPhase.THINKING -> {
            title = "Thinking…"
            hint = screenHint(state)
        }
        AgentPhase.SPEAKING -> {
            title = "Speaking…"
            hint = if (state.micMuted) {
                screenHint(state)
            } else {
                "Tap the interrupt button to cut in and speak"
            }
        }
        AgentPhase.ERROR -> {
            title = "Something went wrong"
            hint = "Fix the issue below, then tap Go Live"
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StatusOrb(phase = state.phase, micMuted = state.micMuted)
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = cs.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = hint,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${settings.model} • voice ${settings.voiceName}",
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant.copy(alpha = 0.85f),
            letterSpacing = 0.4.sp,
            textAlign = TextAlign.Center,
        )
    }
}

private fun screenHint(state: AgentUiState): String =
    if (state.taskModel) "Gemini does not see your screen" else framesHint(state.framesSent)

private fun framesHint(framesSent: Int): String = when {
    framesSent <= 0 -> "Screen sharing is on"
    framesSent == 1 -> "1 screen frame sent"
    else -> "$framesSent screen frames sent"
}

private fun listeningHint(framesSent: Int): String = when {
    framesSent <= 0 -> "Listening… screen sharing is on"
    framesSent == 1 -> "Listening… 1 screen frame sent"
    else -> "Listening… $framesSent screen frames sent"
}

@Composable
private fun WelcomeCard(
    onAddApiKey: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainerHigh,
        contentColor = cs.onSurface,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BrandMark(size = 30.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Welcome to DroidDive",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                    )
                    Text(
                        text = "Your phone, with a co-pilot",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss welcome",
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Talk or type to a live AI that can see your screen, answer aloud, draw on it and operate your phone. Bring your own Gemini API key — it stays encrypted on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                lineHeight = 18.sp,
                modifier = Modifier.padding(end = 8.dp),
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onAddApiKey,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp)
                    .height(48.dp),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = cs.primary.copy(alpha = 0.16f),
                    contentColor = cs.primary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Add Gemini API key",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun PrivacyFootnote(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = cs.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(14.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "While live, your microphone is streamed to Google's Gemini API. If you set up a task model, only that model gets your screen, and only during a task. Without one, Gemini gets the screen too. Secure windows may appear black. Stop any time.",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Captured frames skip the DroidDive HUD and ink on Android 14+ with Accessibility on (no flicker); on older versions the HUD may appear.",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "While DroidDive speaks, tapping the mic button interrupts it; when it's quiet, the same button mutes or unmutes.",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                lineHeight = 16.sp,
            )
        }
    }
}
