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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TestModeBank {

    private fun bankOf(vararg modes: Pair<Double, Double>, damping: Double = 0.0): ModeBank {
        val set = ModeSet(modes.size)
        set.size = modes.size
        modes.forEachIndexed { i, (ratio, decay) -> set.set(i, ratio, decay, 1.0, 1.0) }
        return ModeBank(modes.size).also { it.setup(set, 1.0, 1.0, damping, FRAME_RATE) }
    }

    private fun ring(bank: ModeBank, seconds: Double, isStruck: Boolean = true): FloatArray {
        val input = FloatArray(BLOCK)
        val output = FloatArray(BLOCK)
        val sound = FloatArray((seconds * FRAME_RATE / BLOCK).toInt() * BLOCK)
        for (start in sound.indices step BLOCK) {
            input[0] = if (isStruck && start == 0) 1.0f else 0.0f
            bank.process(input, output)
            output.copyInto(sound, start)
        }
        return sound
    }

    /** Measure one frequency in part of the sound. */
    private fun measure(sound: FloatArray, frequency: Double, start: Int, length: Int): Pair<Double, Double> {
        var real = 0.0
        var imaginary = 0.0
        for (n in 0 until length) {
            val window = 0.5 - (0.5 * cos(2.0 * PI * n / length))
            val angle = 2.0 * PI * frequency * (start + n) / FRAME_RATE
            real += window * sound[start + n] * cos(angle)
            imaginary -= window * sound[start + n] * sin(angle)
        }
        return hypot(real, imaginary) to atan2(imaginary, real)
    }

    /** Find the frequency from how much the phase drifts. */
    private fun frequencyNear(sound: FloatArray, expected: Double): Double {
        val length = sound.size / 2
        val gap = sound.size / 8
        val first = measure(sound, expected, 0, length).second
        val second = measure(sound, expected, gap, length).second
        var drift = second - first
        while (drift > PI) drift -= 2.0 * PI
        while (drift < -PI) drift += 2.0 * PI
        return expected + (drift * FRAME_RATE / (2.0 * PI * gap))
    }

    @Test
    fun testModesAreInTune() {
        for (frequency in listOf(40.0, 123.4, 1000.0, 5000.0)) {
            val measured = frequencyNear(ring(bankOf(frequency to 20.0), 1.0), frequency)
            val cents = 1200.0 * log2(measured / frequency)
            assertTrue(abs(cents) < 1.0, "$frequency Hz is off by $cents cents")
        }
    }

    @Test
    fun testBentModesAreInTune() {
        for (frequency in listOf(60.0, 1000.0, 3000.0)) {
            val bank = bankOf(frequency to 20.0)
            bank.setPitchRatio(1.1)
            val measured = frequencyNear(ring(bank, 0.5), 1.1 * frequency)
            val cents = 1200.0 * log2(measured / (1.1 * frequency))
            assertTrue(abs(cents) < 1.0, "$frequency Hz is off by $cents cents")
        }
    }

    @Test
    fun testModesDecayOnTime() {
        for ((frequency, decay) in listOf(50.0 to 1.5, 500.0 to 0.5, 4000.0 to 0.3)) {
            val sound = ring(bankOf(frequency to decay), decay + 0.1)
            val length = (0.1 * FRAME_RATE).toInt()
            val later = (0.5 * decay * FRAME_RATE).toInt()
            val drop = 20.0 * log10(measure(sound, frequency, 0, length).first /
                    measure(sound, frequency, later, length).first)
            assertEquals(30.0, drop, 0.5, "Decay in half of $decay seconds at $frequency Hz")
        }
    }

    @Test
    fun testDampingShortensHighModes() {
        fun drop(damping: Double, frequency: Double): Double {
            // The ratios are relative to 100 Hz.
            val set = ModeSet(2)
            set.size = 2
            set.set(0, 1.0, 1.0, 1.0, 1.0)
            set.set(1, 8.0, 1.0, 1.0, 1.0)
            val bank = ModeBank(2).also { it.setup(set, 100.0, 1.0, damping, FRAME_RATE) }
            val sound = ring(bank, 0.4)
            val length = (0.1 * FRAME_RATE).toInt()
            return 20.0 * log10(measure(sound, frequency, 0, length).first /
                    measure(sound, frequency, 2 * length, length).first)
        }
        assertEquals(12.0, drop(0.0, 800.0), 0.5)
        assertEquals(24.0, drop(1.0 / 3.0, 800.0), 1.0)
        assertEquals(12.0, drop(1.0 / 3.0, 100.0), 0.5)
    }

    @Test
    fun testBendingDoesNotChangeTheLevel() {
        val bank = bankOf(300.0 to 1000.0)
        ring(bank, 0.1)
        val before = bank.energy
        for (i in 0 until 2000) {
            bank.setPitchRatio(1.0 + (0.1 * (i % 100) / 100.0))
            ring(bank, 0.0002 * BLOCK, isStruck = false)
        }
        assertTrue(bank.energy <= before, "Bending must not add energy")
        assertTrue(bank.energy > 0.9f * before, "Bending should not lose energy")
    }

    @Test
    fun testBecomesSilentAndCanBeStruckAgain() {
        val bank = bankOf(200.0 to 0.1, 3000.0 to 0.05)
        ring(bank, 0.5)
        assertEquals(0.0f, bank.energy)
        assertTrue(ring(bank, 0.5, isStruck = false).all { it == 0.0f })
        assertTrue(ring(bank, 0.02).any { it > 0.5f })
    }

    @Test
    fun testVeryHighModesAreSilent() {
        assertTrue(ring(bankOf(30000.0 to 1.0), 0.1).all { it == 0.0f })
    }

    companion object {
        private const val FRAME_RATE = 44100.0
        private const val BLOCK = 8
    }
}
