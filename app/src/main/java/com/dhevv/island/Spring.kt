package com.dhevv.island

import kotlin.math.abs

/**
 * Spring fisika (damped harmonic oscillator, massa = 1).
 *
 * Diintegrasi dengan sub-step 1/240 detik, jadi tetap stabil & halus
 * di layar 60 / 90 / 120 Hz, dan tidak "meledak" kalau ada frame yang telat.
 *
 * damping ratio = damping / (2 * sqrt(stiffness))
 *   < 1  -> ada sedikit overshoot (kenyal, ala iOS)
 *   = 1  -> tanpa overshoot
 */
class Spring(
    var value: Float,
    var stiffness: Float,
    var damping: Float,
    private val eps: Float = 0.05f,
) {
    var target: Float = value
    var velocity: Float = 0f

    val isSettled: Boolean
        get() = abs(target - value) < eps && abs(velocity) < eps * 4f

    fun step(dt: Float) {
        var left = if (dt > 0.05f) 0.05f else dt
        while (left > 0f) {
            val h = if (left > SUB) SUB else left
            val acc = -stiffness * (value - target) - damping * velocity
            velocity += acc * h
            value += velocity * h
            left -= h
        }
        if (isSettled) {
            value = target
            velocity = 0f
        }
    }

    fun snap(v: Float) {
        value = v
        target = v
        velocity = 0f
    }

    private companion object {
        const val SUB = 1f / 240f
    }
}
