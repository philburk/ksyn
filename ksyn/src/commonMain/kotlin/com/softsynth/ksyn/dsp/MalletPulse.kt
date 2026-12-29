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

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow

/**
 * Force of a stick, mallet or hand when it hits something.
 *
 * The force rises quickly and then falls away smoothly. A hard mallet is in contact for less time than
 * a soft one, so it makes a shorter pulse with more high frequencies.
 *
 * This does not simulate the collision. It is just an impulse sent through two identical low pass filters.
 * So it cannot become unstable, and hits can overlap.
 */
class MalletPulse {
    private var pole = 0.0
    private var impulse = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    /** False when the pulse has finished. */
    val isActive: Boolean
        get() = impulse != 0.0 || y1 != 0.0 || y2 != 0.0

    /**
     * Start a hit. The sum of the pulse will be the [strength].
     *
     * @param seconds from the start of the pulse until its peak
     */
    fun strike(strength: Double, seconds: Double, frameRate: Double) {
        pole = poleFor(seconds, frameRate)
        impulse += strength
    }

    fun next(): Float {
        val gain = 1.0 - pole
        y1 = (gain * impulse) + (pole * y1)
        y2 = (gain * y1) + (pole * y2)
        impulse = 0.0
        if (abs(y1) + abs(y2) < SILENCE) {
            y1 = 0.0
            y2 = 0.0
        }
        return y2.toFloat()
    }

    fun clear() {
        impulse = 0.0
        y1 = 0.0
        y2 = 0.0
    }

    companion object {
        private const val SILENCE = 1.0e-9

        private fun poleFor(seconds: Double, frameRate: Double): Double = exp(-1.0 / (seconds * frameRate))

        /**
         * @param omega radian frequency, 2 * PI * frequency / frameRate
         * @return level of the pulse at this frequency, for a strength of 1.0
         */
        fun gainAt(omega: Double, seconds: Double, frameRate: Double): Double {
            val p = poleFor(seconds, frameRate)
            return (1.0 - p).pow(2) / (1.0 - (2.0 * p * cos(omega)) + (p * p))
        }
    }
}
