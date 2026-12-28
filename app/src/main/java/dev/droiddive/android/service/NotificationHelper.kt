package dev.droiddive.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.droiddive.android.MainActivity
import dev.droiddive.android.R
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.headline
import dev.droiddive.android.runtime.isActive

/**
 * W20: builds and updates the single ongoing foreground-service notification for a live session.
 *
 * Decisions:
 * - Channel `droiddive_live` is created and idempotently via [ensureChannel].
 *   IMPORTANCE_LOW + no sound/vibration, badge disabled, lockscreen visibility PRIVATE so
 *   captions and errors are not exposed on the lock screen.
 * - All visible notification strings are self-contained constants (no string-resource
 *   dependency, so a missing/renamed resource can never break the FGS start path). The only
 *   resource reference is the status-bar icon `R.drawable.ic_stat_droiddive`.
 * - Notification text is sanitized: API-key-shaped substrings and `key=...` patterns are
 *   redacted, newlines collapsed, and lengths capped.
 * - Mute/stop actions target [AgentForegroundService] via `PendingIntent.getService` with
 *   distinct request codes (101/102); the content intent opens [MainActivity] (request 100).
 *   All PendingIntents are immutable + `FLAG_UPDATE_CURRENT` (API 31+ requirement).
 * - [update] catches `SecurityException` (e.g. Android 13+ POST_NOTIFICATIONS denied); the
 *   foreground service itself still runs and appears in the Task Manager.
 */
class NotificationHelper(private val context: Context) {

    private val appContext: Context = context.applicationContext ?: context

    private val notificationManager: NotificationManager? =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    init {
        ensureChannel()
    }

    /** Creates the low-importance live-session notification channel. Safe to call repeatedly. */
    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = notificationManager ?: return
        try {
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel =
                    NotificationChannel(
                        CHANNEL_ID,
                        CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = CHANNEL_DESCRIPTION
                        setShowBadge(false)
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                        setSound(null, null)
                        enableVibration(false)
                        enableLights(false)
                    }
                manager.createNotificationChannel(channel)
            }
        } catch (_: RuntimeException) {
            // Channel creation is best-effort; the notification will still post on API < 26
            // and on API 26+ the system tolerates a missing channel for foreground services.
        }
    }

    /** Builds the ongoing foreground notification for the current runtime [state]. */
    fun build(state: AgentUiState): Notification {
        val contentIntent =
            PendingIntent.getActivity(
                appContext,
                REQUEST_CONTENT,
                Intent(appContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val muteTitle = if (state.micMuted) "Unmute" else "Mute"
        val muteIntent = servicePendingIntent(AgentForegroundService.ACTION_TOGGLE_MUTE, REQUEST_TOGGLE_MUTE)
        val stopIntent = servicePendingIntent(AgentForegroundService.ACTION_STOP, REQUEST_STOP)

        val title = if (state.voiceLost) "DroidDive · Voice reconnecting…" else titleFor(state.phase)
        val text = contentTextFor(state)

        val builder =
            NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_droiddive)
                .setColor(ACCENT_COLOR)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setAutoCancel(false)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(contentIntent)
                .addAction(0, muteTitle, muteIntent)
                .addAction(0, "End session", stopIntent)

        if (state.task.isActive()) {
            builder.addAction(
                0,
                "Stop task",
                servicePendingIntent(AgentForegroundService.ACTION_STOP_TASK, REQUEST_STOP_TASK),
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }

        return builder.build()
    }

    /** Updates the foreground notification in place. Never throws on missing notification permission. */
    fun update(state: AgentUiState) {
        val manager = notificationManager ?: return
        try {
            manager.notify(NOTIFICATION_ID, build(state))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied (API 33+) or notifications disabled: ignore.
        }
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            appContext,
            requestCode,
            Intent(appContext, AgentForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun titleFor(phase: AgentPhase): String =
        when (phase) {
            AgentPhase.CONNECTING -> "DroidDive · Connecting…"
            AgentPhase.LIVE -> "DroidDive is live"
            AgentPhase.THINKING -> "DroidDive · Working on it…"
            AgentPhase.SPEAKING -> "DroidDive is speaking"
            AgentPhase.ERROR -> "DroidDive · Needs attention"
            AgentPhase.IDLE -> "DroidDive"
        }

    private fun contentTextFor(state: AgentUiState): String {
        val error = sanitizeNotificationText(state.lastError, MAX_ERROR_CHARS)
        if (error.isNotEmpty()) return error

        if (state.directRequest != null) return "Waiting for your approval"
        // Only the state, because status and questions can quote the screen.
        state.task?.takeIf { it.isActive() }?.let { return it.headline() }

        val caption = sanitizeNotificationText(state.captions, MAX_CAPTION_CHARS)
        if (caption.isNotEmpty()) return caption

        val tool = sanitizeNotificationText(state.activeTool, MAX_TOOL_CHARS)
        if (tool.isNotEmpty()) return "Using $tool…"

        if (state.voiceLost) return "Voice is not connected"
        return if (state.micMuted) {
            "Microphone muted — tap to unmute"
        } else {
            "Listening — tap to open"
        }
    }

    companion object {
        const val NOTIFICATION_ID: Int = 4201
        const val CHANNEL_ID: String = "droiddive_live"

        private const val CHANNEL_NAME: String = "DroidDive live session"
        private const val CHANNEL_DESCRIPTION: String =
            "Shows when DroidDive is live, with controls to mute the microphone or stop the session."

        private const val REQUEST_CONTENT: Int = 100
        private const val REQUEST_TOGGLE_MUTE: Int = 101
        private const val REQUEST_STOP: Int = 102
        private const val REQUEST_STOP_TASK: Int = 103

        private const val ACCENT_COLOR: Int = 0xFF5EE7F7.toInt()
        private const val MAX_ERROR_CHARS: Int = 120
        private const val MAX_CAPTION_CHARS: Int = 100
        private const val MAX_TOOL_CHARS: Int = 40

        private val KEY_VALUE_REGEX =
            Regex("(?i)\\b(api[_-]?key|key|token|authorization)\\s*[=:]\\s*\\S+")
        private val GOOGLE_KEY_REGEX = Regex("(AIza|\\bAQ\\.)[0-9A-Za-z_.\\-]{8,}")
        private val BEARER_REGEX = Regex("(?i)\\bbearer\\s+\\S+")
        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Collapses whitespace, redacts API-key-shaped material and caps length so untrusted
         * error text/captions never leak credentials into notifications.
         */
        internal fun sanitizeNotificationText(raw: String?, maxLength: Int): String {
            if (raw.isNullOrBlank()) return ""
            var text = raw.trim()
            text = KEY_VALUE_REGEX.replace(text) { match ->
                val name = match.groupValues[1]
                "$name=[redacted]"
            }
            text = BEARER_REGEX.replace(text, "Bearer [redacted]")
            text = GOOGLE_KEY_REGEX.replace(text, "[redacted]")
            text = WHITESPACE_REGEX.replace(text, " ").trim()
            if (text.length <= maxLength) return text
            val limit = (maxLength - 1).coerceAtLeast(1)
            return text.take(limit).trimEnd() + "…"
        }
    }
}
