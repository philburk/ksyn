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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestReedPipe {

    private fun runFrames(unit: ReedPipe, numFrames: Int): FloatArray {
        val blocks = numFrames / Synthesizer.FRAMES_PER_BLOCK
        val samples = FloatArray(blocks * Synthesizer.FRAMES_PER_BLOCK)
        for (b in 0 until blocks) {
            unit.generate()
            unit.output.getValues().copyInto(
                samples, b * Synthesizer.FRAMES_PER_BLOCK, 0, Synthesizer.FRAMES_PER_BLOCK
            )
        }
        assertTrue(samples.all { it.isFinite() }, "Samples must stay finite")
        return samples
    }

    private fun rms(samples: FloatArray): Double = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

    private fun peak(samples: FloatArray): Float = samples.maxOf { abs(it) }

    /** Measure a sine wave component using a Hann window. */
    private fun component(samples: FloatArray, start: Int, size: Int, omega: Double): Pair<Double, Double> {
        var real = 0.0
        var imag = 0.0
        for (n in 0 until size) {
            val windowed = samples[start + n] * (0.5 - (0.5 * cos(2.0 * PI * n / size)))
            real += windowed * cos(omega * (start + n))
            imag -= windowed * sin(omega * (start + n))
        }
        return Pair(real, imag)
    }

    /** @return level in dB of the first harmonics, relative to the fundamental */
    private fun harmonicLevels(samples: FloatArray, frequency: Double, frameRate: Double): List<Double> {
        val omega = 2.0 * PI * frequency / frameRate
        val magnitudes = (1..6).map { harmonic ->
            val (real, imag) = component(samples, 0, samples.size, omega * harmonic)
            hypot(real, imag)
        }
        return magnitudes.map { 20.0 * log10((it / magnitudes[0]) + 1.0e-9) }
    }

    /**
     * When the pipe overblows, the fundamental nearly disappears.
     * The bell brightens the output so a harmonic may be a little stronger than the fundamental.
     */
    private fun isWrongRegister(levels: List<Double>) = levels.any { it > 6.0 }

    /** Error in cents from the expected pitch, based on the change in phase of the fundamental. */
    private fun centsError(samples: FloatArray, frequency: Double, frameRate: Double): Double {
        val omega = 2.0 * PI * frequency / frameRate
        val hop = 800
        val size = samples.size - hop
        val (real1, imag1) = component(samples, 0, size, omega)
        val (real2, imag2) = component(samples, hop, size, omega)
        var change = atan2(imag2, real2) - atan2(imag1, real1)
        while (change > PI) change -= 2.0 * PI
        while (change < -PI) change += 2.0 * PI
        return 1200.0 * log2(1.0 + (change / (hop * omega)))
    }

    /** Use the same noise every time so that the tests are repeatable. */
    private fun createPipe(freq: Double, cone: Double, breath: Double) = ReedPipe().apply {
        turbulence.setSeed(12345)
        frequency.set(freq)
        conicity.set(cone)
        breathPressure.set(breath)
    }

    @Test
    fun testPitchAndRegisterAcrossRange() {
        val problems = mutableListOf<String>()
        for (cone in listOf(0.0, 1.0)) {
            for (freq in listOf(65.41, 116.54, 233.08, 466.16, 932.33)) {
                for (breath in listOf(0.6, 0.75, 0.95)) {
                    val pipe = createPipe(freq, cone, breath)
                    runFrames(pipe, 24000)
                    val steady = runFrames(pipe, 8000)
                    val cents = centsError(steady, freq, pipe.frameRate)
                    val levels = harmonicLevels(steady, freq, pipe.frameRate)
                    val level = rms(steady)
                    if (abs(cents) > 15.0 || isWrongRegister(levels) || level !in 0.1..0.7) {
                        problems.add(
                            "cone=$cone $freq Hz breath=$breath: cents=$cents, rms=$level, dB=${levels.map { it.roundToInt() }}"
                        )
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test
    fun testBrightnessAndStiffnessKeepPitch() {
        val problems = mutableListOf<String>()
        for (cone in listOf(0.0, 0.5, 1.0)) {
            for (bright in listOf(0.0, 0.5, 1.0)) {
                for (stiffness in listOf(0.45, 0.6, 0.7)) {
                    val pipe = createPipe(233.08, cone, 0.75)
                    pipe.brightness.set(bright)
                    pipe.reedStiffness.set(stiffness)
                    runFrames(pipe, 16000)
                    val steady = runFrames(pipe, 8000)
                    val cents = centsError(steady, 233.08, pipe.frameRate)
                    val levels = harmonicLevels(steady, 233.08, pipe.frameRate)
                    if (abs(cents) > 15.0 || isWrongRegister(levels) || rms(steady) < 0.1) {
                        problems.add(
                            "cone=$cone brightness=$bright stiffness=$stiffness: cents=$cents, " +
                                    "rms=${rms(steady)}, dB=${levels.map { it.roundToInt() }}"
                        )
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    /** Bright, breathy cones used to jump up an octave on some notes. */
    @Test
    fun testBrightConeDoesNotOverblow() {
        val problems = mutableListOf<String>()
        for (semitone in 0..48 step 3) {
            val freq = 73.42 * 2.0.pow(semitone / 12.0)
            for (breath in listOf(0.6, 0.75, 0.85, 0.95)) {
                val pipe = createPipe(freq, 1.0, breath)
                pipe.brightness.set(0.8)
                pipe.breathNoise.set(0.08)
                runFrames(pipe, 20000)
                val levels = harmonicLevels(runFrames(pipe, 4000), freq, pipe.frameRate)
                if (isWrongRegister(levels)) {
                    problems.add("$freq Hz breath=$breath: dB=${levels.map { it.roundToInt() }}")
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    /**
     * The breath of a player rises gradually. High notes used to be silent, or jump up an octave,
     * unless the breath started suddenly.
     */
    @Test
    fun testGradualBreathSpeaksInRightRegister() {
        val problems = mutableListOf<String>()
        for (cone in listOf(0.0, 0.9, 1.0)) {
            for (pitch in 46..94 step 3) {
                val freq = 440.0 * 2.0.pow((pitch - 69) / 12.0)
                for (breath in listOf(0.6, 0.75, 0.95)) {
                    for (attack in listOf(0.02, 0.1)) {
                        val pipe = createPipe(freq, cone, 0.0)
                        pipe.reedStiffness.set(0.7)
                        pipe.brightness.set(0.9)
                        val attackBlocks = (attack * pipe.frameRate / Synthesizer.FRAMES_PER_BLOCK).toInt()
                        for (block in 1..attackBlocks) {
                            pipe.breathPressure.set(breath * block / attackBlocks)
                            pipe.generate()
                        }
                        runFrames(pipe, 16000)
                        val steady = runFrames(pipe, 4000)
                        val levels = harmonicLevels(steady, freq, pipe.frameRate)
                        val level = rms(steady)
                        if (level < 0.1 || isWrongRegister(levels)) {
                            problems.add(
                                "cone=$cone pitch=$pitch breath=$breath attack=$attack: " +
                                        "rms=$level, dB=${levels.map { it.roundToInt() }}"
                            )
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test
    fun testTooMuchBreathStillSpeaks() {
        for (cone in listOf(0.0, 1.0)) {
            val pipe = createPipe(220.0, cone, 5.0)
            runFrames(pipe, 24000)
            val level = rms(runFrames(pipe, 8000))
            assertTrue(level > 0.1, "Reed should not choke, cone=$cone, got $level")
        }
    }

    @Test
    fun testCylinderHasOddHarmonicsAndConeHasAll() {
        val cylinder = createPipe(220.0, 0.0, 0.75)
        runFrames(cylinder, 16000)
        val cylinderLevels = harmonicLevels(runFrames(cylinder, 8000), 220.0, cylinder.frameRate)
        assertTrue(
            cylinderLevels[1] < cylinderLevels[2] - 10.0,
            "Cylinder should have a weak 2nd harmonic, got $cylinderLevels"
        )

        val cone = createPipe(220.0, 1.0, 0.75)
        runFrames(cone, 16000)
        val coneLevels = harmonicLevels(runFrames(cone, 8000), 220.0, cone.frameRate)
        assertTrue(coneLevels[1] > -12.0, "Cone should have a strong 2nd harmonic, got $coneLevels")
    }

    @Test
    fun testSilentWithWeakBreathAndNoDC() {
        for (cone in listOf(0.0, 1.0)) {
            val weak = createPipe(220.0, cone, 0.3)
            runFrames(weak, 16000)
            val weakLevel = rms(runFrames(weak, 8000))
            assertTrue(weakLevel < 0.02, "Weak breath should only be a faint noise, cone=$cone, got $weakLevel")

            val strong = createPipe(220.5, cone, 0.8) // 200 frames per period at 44100
            runFrames(strong, 16000)
            val steady = runFrames(strong, 8000)
            val mean = steady.sumOf { it.toDouble() } / steady.size
            assertTrue(abs(mean) < 0.005, "Output should not have DC, cone=$cone, got $mean")
        }
    }

    @Test
    fun testExtremesStayBounded() {
        val pipe = ReedPipe()
        pipe.breathNoise.set(1.0)
        for (freq in listOf(1.0, 50.0, 2000.0, 20000.0)) {
            for (cone in listOf(-1.0, 0.0, 1.0, 2.0)) {
                for (stiffness in listOf(0.0, 0.3, 0.8, 5.0)) {
                    for (bright in listOf(-1.0, 0.0, 1.0, 2.0)) {
                        for (breath in listOf(-5.0, 0.0, 1.2, 5.0)) {
                            pipe.frequency.set(freq)
                            pipe.conicity.set(cone)
                            pipe.reedStiffness.set(stiffness)
                            pipe.brightness.set(bright)
                            pipe.breathPressure.set(breath)
                            pipe.input.set(breath)
                            val level = peak(runFrames(pipe, 800))
                            assertTrue(
                                level < 4.0f,
                                "peak=$level at f=$freq cone=$cone stiffness=$stiffness bright=$bright breath=$breath"
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun testSlurUpwardKeepsSounding() {
        for (cone in listOf(0.0, 1.0)) {
            val pipe = createPipe(233.08, cone, 0.75)
            runFrames(pipe, 16000)
            pipe.frequency.set(349.23)
            var quietest = 1.0
            repeat(8) {
                quietest = minOf(quietest, rms(runFrames(pipe, 1000)))
            }
            assertTrue(quietest > 0.1, "Slur should not have a gap, cone=$cone, got $quietest")
            val steady = runFrames(pipe, 8000)
            val cents = centsError(steady, 349.23, pipe.frameRate)
            assertTrue(abs(cents) < 15.0, "Slur should land on pitch, cone=$cone, got $cents cents")
        }
    }

    @Test
    fun testAutoDisable() {
        val pipe = createPipe(220.0, 1.0, 0.75)
        pipe.setupAutoDisable()
        assertFalse(pipe.isEnabled)
        pipe.isEnabled = true
        runFrames(pipe, 20000)
        assertTrue(pipe.isEnabled, "Should stay enabled while blowing")

        // Too weak to oscillate, but still blowing.
        pipe.breathPressure.set(0.2)
        runFrames(pipe, 40000)
        assertTrue(pipe.isEnabled, "Should stay enabled during a weak breath")

        pipe.breathPressure.set(0.0)
        var frames = 0
        while (pipe.isEnabled && frames < 100000) {
            pipe.generate()
            frames += Synthesizer.FRAMES_PER_BLOCK
        }
        assertFalse(pipe.isEnabled, "Should be disabled after the breath stops")
        assertTrue(frames < 60000, "Should become quiet quickly, took $frames frames")
    }
}
