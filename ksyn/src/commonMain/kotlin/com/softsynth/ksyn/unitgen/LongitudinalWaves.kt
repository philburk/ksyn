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

package com.softsynth.ksyn.unitgen

import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp

/**
 * Metallic sound of the compression waves that travel along a string.
 *
 * A string gets a little longer when it moves sideways, so its tension follows the square of the motion.
 * That shakes the string along its length, where it has its own resonances at much higher frequencies.
 *
 * Squaring the sound of a stiff string makes sums of its partials. They are slightly flat compared
 * to the nearest partial, so they beat with it. These are called phantom partials.
 * They grow by 2 dB when the string gets 1 dB louder, so they are heard most in loud low notes.
 */
internal class LongitudinalWaves : UnitGenerator() {
    /** Sound of the strings. */
    val input = UnitInputPort("Input")

    /** Frequency of the lowest resonance in Hz. */
    val frequency = UnitInputPort("Frequency", 800.0)
    val level = UnitInputPort("Level", 1.0)
    val output = UnitOutputPort("Output")

    private class Resonator {
        private var gain = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        /** The gain is about 1.0 at the center frequency. */
        fun setup(frequency: Double, bandwidth: Double, frameRate: Double) {
            val radius = exp(-PI * bandwidth / frameRate)
            a1 = 2.0 * radius * cos(2.0 * PI * frequency / frameRate)
            a2 = -radius * radius
            gain = 0.5 * (1.0 - (radius * radius))
        }

        /** @param difference between this input and the one from two frames ago, which blocks DC */
        fun process(difference: Double): Double {
            val y0 = (gain * difference) + (a1 * y1) + (a2 * y2)
            y2 = y1
            y1 = y0
            return y0
        }

        fun clear() {
            y1 = 0.0
            y2 = 0.0
        }
    }

    private val resonator1 = Resonator()
    private val resonator2 = Resonator()
    private var x1 = 0.0
    private var x2 = 0.0
    private var blockFrequency = -1.0f

    init {
        for (port in listOf(input, frequency, level)) addPort(port)
        addPort(output)
    }

    override fun generate() {
        val inputs = input.getValues()
        val outputs = output.getValues()
        val currentFrequency = frequency.getValues()[0]
        val currentLevel = level.getValues()[0]
        if (currentFrequency != blockFrequency) {
            blockFrequency = currentFrequency
            // Stay well below the Nyquist frequency.
            val base = currentFrequency.toDouble().coerceIn(20.0, 0.2 * frameRate)
            resonator1.setup(base, BANDWIDTH, frameRate)
            resonator2.setup(2.0 * base, BANDWIDTH, frameRate)
        }
        for (i in outputs.indices) {
            val x0 = inputs[i].toDouble() * inputs[i]
            val difference = x0 - x2
            x2 = x1
            x1 = x0
            val sum = resonator1.process(difference) + (SECOND_LEVEL * resonator2.process(difference))
            outputs[i] = (currentLevel * sum).toFloat()
        }
    }

    fun clear() {
        x1 = 0.0
        x2 = 0.0
        resonator1.clear()
        resonator2.clear()
    }

    private companion object {
        /** In Hz. Wide enough to include a few partials of a low note. */
        const val BANDWIDTH = 70.0
        const val SECOND_LEVEL = 0.7
    }
}
