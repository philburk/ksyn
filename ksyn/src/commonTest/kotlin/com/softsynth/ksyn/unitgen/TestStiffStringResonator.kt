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

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.dsp.DispersionFilter
import com.softsynth.math.AudioMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

class TestStiffStringResonator {

    /** Strike the string with an impulse and return the sound. */
    private fun ring(frequency: Double, inharmonicity: Double, seconds: Double, decay: Double = 10.0): FloatArray {
        val string = StiffStringResonator(minFrequency = 26.0)
        string.frequency.setValueInternal(0, frequency.toFloat())
        string.inharmonicity.setValueInternal(0, inharmonicity.toFloat())
        string.decay.setValueInternal(0, decay.toFloat())
        string.brightness.setValueInternal(0, 1.0f)
        val numBlocks = (seconds * string.frameRate / Synthesizer.FRAMES_PER_BLOCK).toInt()
        val sound = FloatArray(numBlocks * Synthesizer.FRAMES_PER_BLOCK)
        val input = string.input.getValues()
        for (block in 0 until numBlocks) {
            input[0] = if (block == 0) 1.0f else 0.0f
            string.generate()
            val output = string.output.getValues()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                sound[(block * Synthesizer.FRAMES_PER_BLOCK) + i] = output[i]
            }
        }
        return sound
    }

    private fun magnitude(sound: FloatArray, frequency: Double): Double {
        var real = 0.0
        var imaginary = 0.0
        for (n in sound.indices) {
            val sample = sound[n] * (0.5 - (0.5 * cos(2.0 * PI * n / sound.size)))
            val angle = 2.0 * PI * frequency * n / FRAME_RATE
            real += sample * cos(angle)
            imaginary += sample * sin(angle)
        }
        return hypot(real, imaginary)
    }

    /** Find the peak near the expected frequency. @return error in cents */
    private fun centsError(sound: FloatArray, expected: Double, range: Double): Double {
        val resolution = 0.25 * FRAME_RATE / sound.size
        val steps = (range / resolution).toInt() + 2
        val magnitudes = (-steps..steps).map { magnitude(sound, expected + (it * resolution)) }
        val best = (1 until magnitudes.size - 1).maxByOrNull { magnitudes[it] }!!
        val before = magnitudes[best - 1]
        val after = magnitudes[best + 1]
        val offset = 0.5 * (before - after) / (before - (2.0 * magnitudes[best]) + after)
        val frequency = expected + ((best - steps + offset) * resolution)
        return 1200.0 * log2(frequency / expected)
    }

    @Test
    fun testFundamentalIsInTune() {
        for ((pitch, inharmonicity) in listOf(21 to 5e-4, 36 to 2e-4, 48 to 1.5e-4, 60 to 3e-4, 84 to 3e-3, 108 to 1e-2)) {
            val frequency = AudioMath.pitchToFrequency(pitch.toDouble())
            val sound = ring(frequency, inharmonicity, seconds = 1.0)
            val error = centsError(sound, frequency, range = 2.0)
            assertTrue(abs(error) < 1.0, "Pitch $pitch is $error cents out of tune")
        }
    }

    @Test
    fun testPartialsAreStretched() {
        // Largest partial to check, and the most it can be wrong.
        for ((pitch, inharmonicity, limit) in listOf(
            Triple(28, 3.0e-4, 16 to 15.0), Triple(45, 1.5e-4, 16 to 15.0), Triple(60, 3.0e-4, 10 to 15.0)
        )) {
            val frequency = AudioMath.pitchToFrequency(pitch.toDouble())
            val sound = ring(frequency, inharmonicity, seconds = 0.6)
            for (partial in listOf(4, 8, limit.first)) {
                val expected = DispersionFilter.partialFrequency(frequency, partial, inharmonicity)
                val error = centsError(sound, expected, range = 0.4 * frequency)
                assertTrue(abs(error) < limit.second, "Pitch $pitch partial $partial is $error cents from a stiff string")
            }
        }
    }

    @Test
    fun testDecayTime() {
        val frequency = 220.0
        val sound = ring(frequency, 2.0e-4, seconds = 1.5, decay = 2.0)
        val window = (0.2 * FRAME_RATE).toInt()
        val early = magnitude(sound.copyOfRange(window, 2 * window), frequency)
        val late = magnitude(sound.copyOfRange(window * 6, window * 7), frequency)
        // One second is half of the decay time, so the level should drop by 30 dB.
        val drop = 20.0 * log2(early / late) / log2(10.0)
        assertTrue(abs(drop - 30.0) < 1.5, "Fundamental should drop 30 dB, got $drop")
    }

    private companion object {
        const val FRAME_RATE = 44100.0
    }
}
