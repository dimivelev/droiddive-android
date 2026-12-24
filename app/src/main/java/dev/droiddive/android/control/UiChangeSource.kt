package dev.droiddive.android.control

/** Point in the stream of UI change events, taken just before an action. */
data class UiChangeMark(val sequence: Long, val elapsedMs: Long)

enum class UiChange { NO_CHANGE, CHANGED, NEW_WINDOW, UNKNOWN }

data class SettleResult(val change: UiChange, val settled: Boolean, val waitedMs: Long)

/** Reports whether the UI changed after an action and when it went quiet. */
interface UiChangeSource {
    fun mark(): UiChangeMark

    suspend fun awaitSettled(since: UiChangeMark, quietMs: Long = 300L, maxMs: Long = 2_000L): SettleResult
}
