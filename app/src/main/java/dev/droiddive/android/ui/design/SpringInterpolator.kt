package dev.droiddive.android.ui.design

import android.animation.TimeInterpolator

/** The same springs for classic Views such as the floating bar. Use it with a duration of [DURATION_MS]. */
class SpringInterpolator(private val curve: SpringCurve = SpringCurve.Arrive) : TimeInterpolator {
    override fun getInterpolation(input: Float): Float = curve.at(input)

    companion object {
        const val DURATION_MS = 900L
    }
}
