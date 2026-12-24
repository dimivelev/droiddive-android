package dev.droiddive.android.debug

import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.control.UiChange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TaskTraceTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun stepsAreValidJsonWithTimings() {
        var now = 100L
        val lines = mutableListOf<String>()
        val trace = TaskTrace({ now }) { lines.add(it) }
        now = 350L
        trace.step("tap", StepOutcome.OK, 80, settleMs = 300, totalMs = 900, UiChange.CHANGED, FrameStatus.SENT)
        trace.userTurn()
        trace.interrupted(byStop = true)

        val step = Json.parseToJsonElement(lines[0]).jsonObject
        assertEquals("250", step["t_ms"]!!.jsonPrimitive.content)
        assertEquals("tap", step["tool"]!!.jsonPrimitive.content)
        assertEquals("CHANGED", step["change"]!!.jsonPrimitive.content)
        assertEquals("true", Json.parseToJsonElement(lines[2]).jsonObject["by_stop"]!!.jsonPrimitive.content)
    }

    @Test
    fun aToolNameThatIsNotDeclaredIsNotWritten() {
        val lines = mutableListOf<String>()
        TaskTrace({ 0L }) { lines.add(it) }.step("my password is hunter2", StepOutcome.FAILED, 0, totalMs = 0)
        assertFalse(lines.single().contains("hunter2"))
        assertTrue(lines.single().contains("\"tool\":\"unknown\""))
    }

    @Test
    fun oldFilesAreRemoved() {
        repeat(25) { index ->
            TaskTrace.toFile(folder.root, wallClockMs = 1_000L + index, nowMs = { 0L }).userTurn()
        }
        val names = folder.root.list()!!.sorted()
        assertEquals(20, names.size)
        assertEquals("trace-1024.jsonl", names.last())
    }
}
