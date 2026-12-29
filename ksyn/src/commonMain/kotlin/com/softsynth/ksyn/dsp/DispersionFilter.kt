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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cascade of identical first-order allpass filters that delays low frequencies more than high ones.
 *
 * Put this inside the feedback loop of a string model to imitate the stiffness of the string.
 * It makes the partials progressively sharp, like the strings of a piano:
 *
 * <pre>
 * partialFrequency(n) = n * f0 * sqrt((1 + B * n * n) / (1 + B))
 * </pre>
 *
 * where B is the inharmonicity. The gain is perfectly flat, so it does not damp the loop.
 *
 * @param maxStages most stages that can be used
 */
class DispersionFilter(val maxStages: Int) {
    private val state = FloatArray(maxStages)
    private var stages = 0
    private var coefficient = 0.0f

    fun process(input: Float): Float {
        val c = coefficient
        var x = input
        for (i in 0 until stages) {
            val y = (c * x) + state[i]
            state[i] = x - (c * y)
            x = y
        }
        return x
    }

    /** Set the internal state to zero. */
    fun clear() {
        state.fill(0.0f)
    }

    /**
     * @param omega radian frequency, 2 * PI * frequency / frameRate, greater than zero
     * @return delay in frames of a sine wave at that frequency
     */
    fun phaseDelayAt(omega: Double): Double = stages * stageDelayAt(coefficient.toDouble(), omega)

    /**
     * Find the coefficient that puts one of the upper partials at the frequency of a stiff string.
     * The other partials will then be close. This is too slow to call for every block.
     *
     * @param frequency fundamental in Hz
     * @param inharmonicity B in the equation above, or zero for a perfectly flexible string
     * @param numStages more stages match more of the partials but use more CPU time
     * @param maxDelay most frames of delay that can be used at low frequencies
     * @param otherDelayAt phase delay of any other filter in the loop, as a function of omega
     */
    fun design(
        frequency: Double,
        inharmonicity: Double,
        frameRate: Double,
        numStages: Int,
        maxDelay: Double,
        otherDelayAt: (Double) -> Double,
    ) {
        // Every stage has a delay of at least one frame.
        val newStages = if (inharmonicity <= 0.0) 0 else min(min(numStages, maxStages), maxDelay.toInt())
        if (newStages != stages) {
            stages = newStages
            clear()
        }
        if (stages <= 0) return

        val partial = (MATCH_FREQUENCY / frequency).toInt().coerceIn(2, MAX_MATCH_PARTIAL)
        val partialFrequency = partialFrequency(frequency, partial, inharmonicity)
            .coerceAtMost(MAX_MATCH_RATIO * frameRate)
        val omega1 = 2.0 * PI * frequency / frameRate
        val omegaN = 2.0 * PI * partialFrequency / frameRate
        // The delay around the loop must be N periods of the partial.
        val neededDifference = (frameRate / frequency) - (partial * frameRate / partialFrequency) -
                (otherDelayAt(omega1) - otherDelayAt(omegaN))
        fun difference(delay: Double): Double {
            val c = coefficientFor(delay)
            return stages * (stageDelayAt(c, omega1) - stageDelayAt(c, omegaN))
        }

        // Increase the delay until the difference is big enough. It stops growing if the delay is too long.
        val maxStageDelay = maxDelay / stages
        val step = maxStageDelay.pow(1.0 / SEARCH_STEPS)
        var low = 1.0
        var high = 1.0
        while (difference(high) < neededDifference) {
            val next = high * step
            if (next > maxStageDelay || difference(next) < difference(high)) break
            low = high
            high = next
        }
        repeat(BISECTIONS) {
            val middle = 0.5 * (low + high)
            if (difference(middle) < neededDifference) low = middle else high = middle
        }
        coefficient = coefficientFor(high).toFloat()
    }

    companion object {
        /** Try to match a partial near this frequency in Hz. Partials far above it are weak. */
        private const val MATCH_FREQUENCY = 4500.0
        private const val MAX_MATCH_PARTIAL = 16
        private const val MAX_MATCH_RATIO = 0.4

        private const val SEARCH_STEPS = 32
        private const val BISECTIONS = 20

        /** @return frequency of a partial of a stiff string, where [partial] is 1 for the fundamental */
        fun partialFrequency(fundamental: Double, partial: Int, inharmonicity: Double): Double =
            partial * fundamental * sqrt((1.0 + (inharmonicity * partial * partial)) / (1.0 + inharmonicity))

        /** @return coefficient for a stage with this many frames of delay at DC */
        private fun coefficientFor(delay: Double): Double = (1.0 - delay) / (1.0 + delay)

        private fun stageDelayAt(coefficient: Double, omega: Double): Double {
            val angle = atan2(coefficient * sin(omega), 1.0 + (coefficient * cos(omega)))
            return (omega - (2.0 * angle)) / omega
        }
    }
}
