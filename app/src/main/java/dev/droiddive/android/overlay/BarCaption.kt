package dev.droiddive.android.overlay

import android.text.StaticLayout
import android.text.TextPaint

/** Cuts the text above the row to a number of lines. */
internal object BarCaption {
    private const val MAX_CHARS = 2000
    private const val MAX_WORD = 30
    private val SPACES = Regex("\\s+")

    fun clean(text: String): String = text.takeLast(MAX_CHARS).replace(SPACES, " ").trim()

    /** The newest words: drops as much of the start as needed. */
    fun tail(text: String, width: Int, maxLines: Int, paint: TextPaint): String {
        if (text.isEmpty() || fits(text, width, maxLines, paint)) return text
        var low = 0
        var high = text.length - 1
        while (low < high) {
            val middle = (low + high) ushr 1
            if (fits(from(text, middle), width, maxLines, paint)) high = middle else low = middle + 1
        }
        // Starts with a whole word, unless that would drop a lot.
        val word = text.indexOf(' ', low - 1)
        return from(text, if (word in low..low + MAX_WORD) word else low)
    }

    private fun from(text: String, start: Int): String = "…" + text.substring(start).trimStart()

    private fun fits(text: String, width: Int, maxLines: Int, paint: TextPaint): Boolean =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1)).build().lineCount <= maxLines
}
