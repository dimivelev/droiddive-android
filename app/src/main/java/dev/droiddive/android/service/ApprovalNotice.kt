package dev.droiddive.android.service

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import dev.droiddive.android.MainActivity
import dev.droiddive.android.R
import dev.droiddive.android.control.ActionGate
import dev.droiddive.android.overlay.CardAction
import dev.droiddive.android.overlay.CardPressGuard
import dev.droiddive.android.overlay.TaskCard
import dev.droiddive.android.overlay.timeText
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map

/**
 * Shows the card of a task as a notification while the app in front hides DroidDive's own panels.
 * An app does that to protect its screen, so nothing is drawn over it by another way.
 */
internal class ApprovalNotice(private val context: Context, private val isPanelHidden: () -> Boolean) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val guard = CardPressGuard(SystemClock::uptimeMillis)
    private var shown = false
    private var hiddenAtMs: Long? = null

    /** Runs until it is cancelled. */
    suspend fun follow(states: Flow<AgentUiState>) {
        states
            .map { state -> state.task?.takeIf { it.isActive() }?.pending ?: state.directRequest }
            // The start of the time to answer changes the request, but not what is shown here.
            .distinctUntilChangedBy { it?.id }
            .collectLatest { request ->
                hide()
                if (request == null) return@collectLatest
                // The panel can also disappear later, when the user goes to another screen.
                do delay(CHECK_MS) while (!isHiddenForGood())
                show(TaskCard.of(request))
                while (keyguard?.isKeyguardLocked != true) delay(LOCK_CHECK_MS)
                hide()
            }
    }

    /** The bar is also away for a moment when the user leaves DroidDive's own page, so this looks twice. */
    private suspend fun isHiddenForGood(): Boolean {
        if (!isPanelHidden()) return false
        delay(CONFIRM_MS)
        return isPanelHidden()
    }

    @Synchronized
    fun accepts(requestId: String): Boolean = shown && guard.accepts(requestId)

    /** A notification leaves more slowly than the card, and must not take the tap that was approved. */
    @Synchronized
    fun removalMs(): Long {
        val hidden = hiddenAtMs
        val justHidden = hidden != null && SystemClock.uptimeMillis() - hidden < REMOVAL_MS
        return if (shown || justHidden) REMOVAL_MS else ActionGate.CARD_REMOVAL_MS
    }

    @Synchronized
    fun hide() {
        if (!shown) return
        shown = false
        hiddenAtMs = SystemClock.uptimeMillis()
        guard.onShown(null)
        manager.cancel(NOTIFICATION_ID)
    }

    @Synchronized
    private fun show(card: TaskCard) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Questions from a task", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Asks for your approval where DroidDive's floating bar is hidden."
            },
        )
        val lines = listOfNotNull(card.source?.let { card.title }) + card.facts.map { (label, value) -> "$label: $value" }
        val text = (lines + card.explanation + timeText(null, card.silence)).filter { it.isNotEmpty() }.joinToString("\n")
        // One line is all that is visible at first, so it starts with what matters most: the text, then the button.
        val short =
            if (card.source != null) {
                card.title
            } else {
                card.facts.reversed().joinToString(" · ") { (_, value) -> value.replace('\n', ' ') }.ifEmpty { card.explanation }
            }
        val builder =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_droiddive)
                .setContentTitle(card.source ?: card.title)
                .setContentText(short)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                // While the screen is shared, as in every live session, Android 15 hides the text of all others.
                // [follow] takes it away when the phone is locked.
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
        for (action in card.actions) {
            val intent =
                when (action) {
                    CardAction.REJECT -> respond(card.requestId, REQUEST_NO, approved = false)
                    CardAction.APPROVE, CardAction.DONE -> respond(card.requestId, REQUEST_YES, approved = true)
                    CardAction.OPEN_APP -> openApp()
                }
            builder.addAction(0, card.label(action), intent)
        }
        shown = true
        guard.onShown(card.requestId)
        try {
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) {
            // Notifications are not allowed. The user can still answer by voice.
        }
    }

    private fun respond(requestId: String, code: Int, approved: Boolean): PendingIntent =
        PendingIntent.getService(
            context,
            code,
            Intent(context, AgentForegroundService::class.java)
                .setAction(AgentForegroundService.ACTION_RESPOND)
                .putExtra(AgentForegroundService.EXTRA_REQUEST_ID, requestId)
                .putExtra(AgentForegroundService.EXTRA_APPROVED, approved),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private companion object {
        const val CHANNEL_ID = "droiddive_questions"
        const val NOTIFICATION_ID = 4202
        const val CHECK_MS = 700L
        const val CONFIRM_MS = 400L
        const val LOCK_CHECK_MS = 500L
        const val REMOVAL_MS = 1_200L

        // Two different codes: the extras alone do not make two PendingIntents different.
        const val REQUEST_YES = 110
        const val REQUEST_NO = 111
        const val REQUEST_OPEN = 112
    }
}
