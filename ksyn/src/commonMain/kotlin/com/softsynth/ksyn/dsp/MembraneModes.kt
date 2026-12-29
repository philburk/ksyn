/*
 * Copyright 2026 Phil Burk
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.softsynth.ksyn.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The modes of an ideal round membrane, such as a drum head, from the lowest frequency to the highest.
 *
 * The shape of a mode has some lines across the middle, called nodal diameters, and some circles
 * that do not move. The shape along the radius is a Bessel function.
 */
object MembraneModes {
    /** Number of modes in the table. */
    const val MAX_MODES = 64

    private class Mode(val diameters: Int, val zero: Double) {
        /** Makes every mode have the same energy for the same strike. */
        val scale = (if (diameters == 0) 1.0 else sqrt(2.0)) / abs(bessel(diameters + 1, zero))
    }

    private val modes: List<Mode> by lazy { calculateModes() }

    /** @return number of lines across the middle that do not move, zero for a round mode */
    fun diametersAt(index: Int): Int = modes[index].diameters

    /** @return frequency relative to the lowest mode */
    fun ratioAt(index: Int): Double = modes[index].zero / modes[0].zero

    /**
     * @param position from 0.0 at the center to 1.0 at the edge
     * @return how much the mode moves at this position. The sign is the direction.
     */
    fun shapeAt(index: Int, position: Double): Double {
        val mode = modes[index]
        return mode.scale * bessel(mode.diameters, mode.zero * position)
    }

    /** Find where each Bessel function is zero, because the edge of a drum cannot move. */
    private fun calculateModes(): List<Mode> {
        val found = ArrayList<Mode>()
        for (diameters in 0 until HIGHEST_ZERO.toInt()) {
            // The first zero is always above this.
            var low = diameters + 1.0
            var lowValue = bessel(diameters, low)
            while (low < HIGHEST_ZERO) {
                val high = low + SEARCH_STEP
                val highValue = bessel(diameters, high)
                if (lowValue * highValue < 0.0) found.add(Mode(diameters, findZero(diameters, low, high)))
                low = high
                lowValue = highValue
            }
        }
        return found.sortedBy { it.zero }.take(MAX_MODES)
    }

    private fun findZero(order: Int, start: Double, end: Double): Double {
        var low = start
        var high = end
        val isRising = bessel(order, low) < 0.0
        repeat(BISECTIONS) {
            val middle = 0.5 * (low + high)
            if ((bessel(order, middle) < 0.0) == isRising) low = middle else high = middle
        }
        return 0.5 * (low + high)
    }

    /** Bessel function of the first kind, from its integral. This sum converges very quickly. */
    internal fun bessel(order: Int, x: Double): Double {
        var sum = 0.5 * (1.0 + cos(order * PI))
        for (i in 1 until INTEGRAL_STEPS) {
            val angle = PI * i / INTEGRAL_STEPS
            sum += cos((order * angle) - (x * sin(angle)))
        }
        return sum / INTEGRAL_STEPS
    }

    /** Just high enough to find [MAX_MODES] modes. */
    private const val HIGHEST_ZERO = 25.0
    private const val SEARCH_STEP = 0.25
    private const val BISECTIONS = 40
    private const val INTEGRAL_STEPS = 64
}
