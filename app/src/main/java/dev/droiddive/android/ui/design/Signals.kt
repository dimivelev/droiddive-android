package dev.droiddive.android.ui.design

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The signals: every state of DroidDive is the same three soft stones, rearranged.
 * Plain Kotlin with no Android or Compose types, so the floating bar (a View) and the app (Compose) share it.
 * All geometry is in a 64 x 64 box.
 */

/** The color a surface takes. Yellow always means that it is the person's turn. */
enum class Ground { BLUE, YELLOW, RED, INK, QUIET, WHITE }

/** Index of each value inside a stone. */
object StoneValue {
    const val X = 0
    const val Y = 1
    const val WIDTH = 2
    const val HEIGHT = 3
    const val RADIUS = 4
    const val DEGREES = 5
    const val HOLE = 6
    const val COUNT = 7
}

private fun stone(x: Float, y: Float, w: Float, h: Float, radius: Float = min(w, h) / 2, degrees: Float = 0f, hole: Boolean = false) =
    floatArrayOf(x, y, w, h, radius, degrees, if (hole) 1f else 0f)

/** A stone that is not needed has no size, so that it can grow back later. */
private fun gone(x: Float = 32f, y: Float = 32f) = floatArrayOf(x, y, 0f, 0f, 9f, 0f, 0f)

/** Writes offsets for x, y, width and height of three stones (12 values) at [t] seconds. */
private typealias Idle = (t: Double, out: FloatArray) -> Unit

class Signal private constructor(
    /** Two signals with the same name are the same arrangement. */
    val name: String,
    val ground: Ground,
    private val first: FloatArray,
    private val second: FloatArray,
    private val third: FloatArray,
    private val idle: Idle? = idleFor(name),
) {
    val moves: Boolean get() = idle != null

    fun stones(): FloatArray = first + second + third

    fun idle(t: Double, out: FloatArray) {
        out.fill(0f)
        idle?.invoke(t, out)
    }

    override fun equals(other: Any?) = other is Signal && other.name == name

    override fun hashCode() = name.hashCode()

    override fun toString() = "Signal($name)"

    companion object {
        // Voice and task states
        val OFF = Signal("off", Ground.INK, stone(32f, 32f, 44f, 44f, 22f), gone(), stone(32f, 32f, 25f, 25f, 12.5f, 0f, hole = true))
        val CONNECTING = Signal("connecting", Ground.BLUE, stone(15f, 32f, 22f, 22f, 11f), stone(49f, 32f, 22f, 22f, 11f), stone(32f, 32f, 9f, 9f, 4.5f))
        val LISTENING = Signal("listening", Ground.BLUE, stone(32f, 32f, 38f, 38f, 19f), gone(), gone())
        val THINKING = Signal("thinking", Ground.BLUE, stone(32f, 18f, 19f, 19f, 9.5f), stone(44f, 39f, 19f, 19f, 9.5f), stone(20f, 39f, 19f, 19f, 9.5f))
        val SPEAKING = Signal("speaking", Ground.BLUE, stone(14f, 32f, 12f, 30f, 6f), stone(32f, 32f, 12f, 46f, 6f), stone(50f, 32f, 12f, 34f, 6f))
        val RECONNECTING = Signal("reconnecting", Ground.BLUE, stone(14f, 40f, 22f, 22f, 11f), stone(50f, 24f, 22f, 22f, 11f), stone(27f, 35f, 8f, 8f, 4f))
        val FAILED = Signal("failed", Ground.RED, stone(32f, 32f, 54f, 14f, 7f, 45f), stone(32f, 32f, 54f, 14f, 7f, -45f), gone())
        val MUTED = Signal("muted", Ground.INK, stone(32f, 32f, 42f, 42f, 21f), stone(32f, 32f, 64f, 11f, 5.5f, 45f, hole = true), gone())
        val STARTING = Signal("starting", Ground.BLUE, stone(14f, 32f, 13f, 13f, 6.5f), stone(32f, 32f, 13f, 13f, 6.5f), stone(50f, 32f, 13f, 13f, 6.5f))
        val RUNNING = Signal("running", Ground.BLUE, stone(39f, 24f, 34f, 13f, 6.5f, 45f), stone(39f, 40f, 34f, 13f, 6.5f, -45f), stone(14f, 32f, 13f, 13f, 6.5f))
        val PAUSED = Signal("paused", Ground.BLUE, stone(21f, 32f, 14f, 42f, 7f), stone(43f, 32f, 14f, 42f, 7f), gone())
        val ASKING = Signal("asking", Ground.YELLOW, stone(32f, 28f, 54f, 38f, 17f), stone(21f, 46f, 15f, 15f, 4f, 45f), stone(32f, 28f, 26f, 8f, 4f, 0f, hole = true))
        val APPROVE = Signal("approve", Ground.YELLOW, stone(17f, 32f, 25f, 40f, 11f), stone(47f, 32f, 25f, 40f, 11f), stone(17f, 32f, 11f, 26f, 5.5f, 0f, hole = true))
        val YOURSELF = Signal("yourself", Ground.YELLOW, stone(24f, 44f, 31f, 13f, 6.5f, 45f), stone(40f, 44f, 31f, 13f, 6.5f, -45f), stone(32f, 30f, 13f, 46f, 6.5f))
        val STOPPING = Signal("stopping", Ground.RED, stone(32f, 32f, 46f, 46f, 16f), gone(), gone())
        val STOPPED = Signal("stopped", Ground.RED, stone(32f, 32f, 32f, 32f, 9f), gone(), gone())
        val TASK_FAILED = Signal("taskfailed", Ground.RED, stone(32f, 32f, 54f, 14f, 7f, 45f), stone(32f, 32f, 54f, 14f, 7f, -45f), gone())
        val DONE = Signal("done", Ground.BLUE, stone(19f, 39f, 30f, 13f, 6.5f, 45f), stone(38f, 33f, 47f, 13f, 6.5f, -47.3f), gone(26f, 46f))
        val UNVERIFIED = Signal("unverified", Ground.YELLOW, stone(16f, 38f, 30f, 13f, 6.5f, 45f), stone(33f, 38f, 33f, 13f, 6.5f, -47.3f), stone(52f, 17f, 13f, 13f, 6.5f))
        val LOOKED = Signal("looked", Ground.BLUE, stone(32f, 32f, 58f, 38f, 19f), stone(32f, 32f, 24f, 24f, 12f, 0f, hole = true), stone(32f, 32f, 10f, 10f, 5f))

        // Settings
        val KEY = Signal("key", Ground.BLUE, stone(19f, 32f, 32f, 32f, 16f), stone(45f, 32f, 34f, 11f, 5.5f), stone(54f, 40f, 11f, 20f, 5.5f))
        val SHUT = Signal("shut", Ground.BLUE, stone(32f, 32f, 46f, 12f, 6f), gone(), gone(32f, 36f))
        val MOUTH = Signal("mouth", Ground.BLUE, stone(32f, 32f, 48f, 40f, 20f), gone(), stone(32f, 37f, 28f, 14f, 7f, 0f, hole = true))
        val DOORS = Signal("doors", Ground.BLUE, stone(20f, 32f, 21f, 48f, 8f), stone(44f, 32f, 21f, 48f, 8f), stone(38f, 33f, 6f, 6f, 3f, 0f, hole = true))
        val OPEN = Signal("open", Ground.BLUE, stone(8f, 32f, 10f, 48f, 5f), stone(56f, 32f, 10f, 48f, 5f), stone(32f, 36f, 20f, 20f, 10f))

        /** One shape and rhythm for each of the voices. */
        fun voice(index: Int): Signal {
            val speed = 5 + (index * 3) % 6
            val swing = 5 + (index * 2) % 8
            return Signal(
                "voice:$index",
                Ground.BLUE,
                stone(14f, 32f, 13f, 22f + (index * 7) % 19),
                stone(32f, 32f, 13f, 30f + (index * 11) % 21),
                stone(50f, 32f, 13f, 20f + (index * 5) % 23),
            ) { t, out ->
                for (i in 0..2) out[i * 4 + 3] = (-swing + swing * sin(t * (speed + i * 1.3) + i * (1 + index * 0.4))).toFloat()
            }
        }

        /** Thinking level 0 (fastest) to 3 (longest): a wider and slower orbit. */
        fun thinkingLevel(level: Int): Signal {
            val reach = doubleArrayOf(9.0, 12.0, 15.0, 18.0)[level]
            val size = floatArrayOf(21f, 20f, 18f, 16f)[level]
            val speed = doubleArrayOf(5.2, 3.6, 2.4, 1.5)[level]
            fun at(i: Int) = stone((32 + reach * cos(angle(i))).toFloat(), (32 + reach * sin(angle(i))).toFloat(), size, size)
            return Signal("think:$level", Ground.BLUE, at(0), at(1), at(2)) { t, out -> orbit(t, reach, speed, 2.5, out) }
        }

        /** Three lines that fill up as the person writes. */
        fun notes(length: Int): Signal {
            fun line(i: Int): FloatArray {
                val w = (length * 1.6f - i * 48).coerceIn(11f, 48f)
                return stone(8 + w / 2, 15f + i * 17, w, 11f)
            }
            return Signal("notes:$length", Ground.BLUE, line(0), line(1), line(2))
        }

        /** Three levels, each 14 to 52 high. */
        fun tune(a: Float, b: Float, c: Float) =
            Signal("tune:$a,$b,$c", Ground.BLUE, stone(14f, 32f, 14f, a), stone(32f, 32f, 14f, b), stone(50f, 32f, 14f, c))
    }
}

private fun angle(i: Int) = i * 2.094 - 1.571

private fun orbit(t: Double, reach: Double, speed: Double, swell: Double, out: FloatArray) {
    for (i in 0..2) {
        val a = t * speed + angle(i)
        val z = (swell * sin(t * speed + i * 2.1)).toFloat()
        out[i * 4] = (reach * (cos(a) - cos(angle(i)))).toFloat()
        out[i * 4 + 1] = (reach * (sin(a) - sin(angle(i)))).toFloat()
        out[i * 4 + 2] = z
        out[i * 4 + 3] = z
    }
}

private fun FloatArray.put(stone: Int, x: Double, y: Double, w: Double, h: Double) {
    this[stone * 4] = x.toFloat()
    this[stone * 4 + 1] = y.toFloat()
    this[stone * 4 + 2] = w.toFloat()
    this[stone * 4 + 3] = h.toFloat()
}

private fun idleFor(name: String): Idle? = when (name) {
    "listening" -> { t, out ->
        val level = 0.5 + 0.28 * sin(t * 5.1) + 0.22 * sin(t * 8.7 + 1)
        val squash = 2.5 * sin(t * 3.3)
        out.put(0, 0.0, 0.0, 14 * level - 3 + squash, 14 * level - 3 - squash)
    }
    "connecting" -> { t, out ->
        val pull = 5 * (1 - cos(t * 3.6)) / 2
        out.put(0, pull, 0.0, 0.0, 0.0)
        out.put(1, -pull, 0.0, 0.0, 0.0)
        out.put(2, 0.0, 0.0, pull - 2, pull - 2)
    }
    "thinking" -> { t, out -> orbit(t, 14.0, 2.5, 4.0, out) }
    "speaking" -> { t, out ->
        out.put(0, 0.0, 0.0, 0.0, -13 + 13 * sin(t * 9.3))
        out.put(1, 0.0, 0.0, 0.0, -18 + 17 * sin(t * 7.1 + 1))
        out.put(2, 0.0, 0.0, 0.0, -14 + 15 * sin(t * 10.7 + 2))
    }
    "reconnecting" -> { t, out ->
        val k = (t * 0.8) % 1
        val z = if (k > 0.85) -5.0 else 0.0
        out.put(0, 0.0, 2 * sin(t * 2), 0.0, 0.0)
        out.put(1, 0.0, -2 * sin(t * 2), 0.0, 0.0)
        out.put(2, if (k < 0.6) k * 13 else (1 - k) * 19.5, -k * 6, z, z)
    }
    "starting" -> { t, out -> for (i in 0..2) out.put(i, 0.0, -8 * max(0.0, sin(t * 6 - i * 0.8)), 0.0, 0.0) }
    "running" -> { t, out ->
        val k = (t * 1.1) % 1
        val push = sin(k * 3.14)
        val fade = -13 * max(0.0, k * 4 - 3)
        out.put(0, 2.5 * push, 0.0, 0.0, 0.0)
        out.put(1, 2.5 * push, 0.0, 0.0, 0.0)
        out.put(2, 17 * k * k, 0.0, fade + 7 * push, fade - 2 * push)
    }
    "stopping" -> { t, out -> (-5 + 5 * sin(t * 7)).let { out.put(0, 0.0, 0.0, it, it) } }
    "mouth" -> { t, out ->
        val o = sin(t * 6) * 0.6 + sin(t * 9.7) * 0.4
        out.put(0, 0.0, 0.0, -2 * o, 6 * o)
        out.put(2, 0.0, 2 * o, -3 * o, 7 * o)
    }
    "open" -> { t, out -> out.put(2, 0.0, -9 * abs(sin(t * 3.4)), 2 * cos(t * 6.8), -2 * cos(t * 6.8)) }
    else -> null
}

/** The closed form of spring(dampingRatio, stiffness = 195f), for places that need a 0..1 curve over [SECONDS]. */
class SpringCurve(private val damping: Double) {
    private val w = 2 * PI / 0.45
    private val d = w * sqrt(1 - damping * damping)

    fun at(p: Float): Float {
        if (p <= 0f) return 0f
        if (p >= 1f) return 1f
        val t = p * SECONDS
        return (1 - exp(-damping * w * t) * (cos(d * t) + damping * w / d * sin(d * t))).toFloat()
    }

    companion object {
        const val SECONDS = 0.9

        /** Stones, buttons and things that arrive. */
        val Arrive = SpringCurve(0.68)

        /** Size, position and layout. */
        val Move = SpringCurve(0.82)
    }
}

/**
 * Moves the stones of one signal on screen. Call [to] when the state changes and [frame] for each drawn frame.
 * A change starts from where the stones are now, including their idle movement, so an interrupted change does not jump.
 */
class SignalMotion(signal: Signal, private val idles: Boolean = true) {
    var signal = signal
        private set
    private var from = signal.stones()
    private var goal = signal.stones()
    private var changedAt = Double.NEGATIVE_INFINITY
    private val offsets = FloatArray(12)

    fun to(next: Signal, seconds: Double, calm: Boolean) {
        if (next == signal) return
        from = FloatArray(StoneValue.COUNT * 3).also { frame(seconds, calm, it) }
        goal = next.stones()
        signal = next
        changedAt = seconds
    }

    /** Fills [out] with 3 x 7 values, ordered as [StoneValue]. Returns false when nothing moves any more. */
    fun frame(seconds: Double, calm: Boolean, out: FloatArray): Boolean {
        if (calm) {
            goal.copyInto(out)
            return false
        }
        val age = seconds - changedAt
        val alive = idles && signal.moves
        if (alive) signal.idle(seconds, offsets)
        val ramp = ((age - 0.35) / 0.7).coerceIn(0.0, 1.0)
        val gain = if (alive) (1 - (1 - ramp) * (1 - ramp)).toFloat() else 0f
        for (i in 0..2) {
            val k = SpringCurve.Arrive.at(((age - i * 0.035) / SpringCurve.SECONDS).coerceIn(0.0, 1.0).toFloat())
            val s = i * StoneValue.COUNT
            for (j in 0 until StoneValue.COUNT) out[s + j] = from[s + j] + (goal[s + j] - from[s + j]) * k
            if (gain > 0f) {
                for (j in 0..3) out[s + j] += offsets[i * 4 + j] * gain
                out[s + StoneValue.RADIUS] += max(0f, offsets[i * 4 + 2] * gain / 2)
            }
            out[s + StoneValue.WIDTH] = max(0f, out[s + StoneValue.WIDTH])
            out[s + StoneValue.HEIGHT] = max(0f, out[s + StoneValue.HEIGHT])
            out[s + StoneValue.RADIUS] = min(out[s + StoneValue.RADIUS], min(out[s + StoneValue.WIDTH], out[s + StoneValue.HEIGHT]) / 2).coerceAtLeast(0f)
            out[s + StoneValue.HOLE] = out[s + StoneValue.HOLE].coerceIn(0f, 1f)
        }
        return alive || age < 1.1
    }
}
