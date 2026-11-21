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
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestBowedString {

    private fun runBlocks(unit: BowedString, blocks: Int): FloatArray {
        val samples = FloatArray(blocks * Synthesizer.FRAMES_PER_BLOCK)
        for (b in 0 until blocks) {
            unit.generate()
            val out = unit.output.getValues()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                val sample = out[i]
                assertTrue(sample.isFinite(), "Sample must stay finite")
                samples[(b * Synthesizer.FRAMES_PER_BLOCK) + i] = sample
            }
        }
        return samples
    }

    private fun rms(samples: FloatArray, fromIndex: Int = 0): Double {
        var sumSq = 0.0
        val count = samples.size - fromIndex
        for (i in fromIndex until samples.size) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / count)
    }

    private fun dftMagnitude(samples: FloatArray, frequency: Double, frameRate: Double): Double {
        var real = 0.0
        var imag = 0.0
        val omega = 2.0 * kotlin.math.PI * frequency / frameRate
        for (n in samples.indices) {
            real += samples[n] * kotlin.math.cos(omega * n)
            imag -= samples[n] * kotlin.math.sin(omega * n)
        }
        return kotlin.math.hypot(real, imag) / samples.size
    }

    private fun measurePitchHz(bowed: BowedString, blocks: Int): Pair<Double, Double> {
        val detector = PitchDetector()
        bowed.output.connect(detector.input)
        var detectedFreq = 0.0
        var confidence = 0.0
        repeat(blocks) {
            bowed.generate()
            detector.generate()
            val period = detector.period.getValues()[0].toDouble()
            detectedFreq = bowed.frameRate / period
            confidence = detector.confidence.getValues()[0].toDouble()
        }
        return Pair(detectedFreq, confidence)
    }

    @Test
    fun testBowStartupAndPitchAccuracy() {
        val testFrequencies = listOf(65.41, 146.83, 220.0, 440.0, 659.25)
        for (freq in testFrequencies) {
            for (bowVel in listOf(0.5, -0.5)) {
                val bowed = BowedString()
                bowed.frequency.set(freq)
                bowed.bowVelocity.set(bowVel)
                bowed.bowPressure.set(0.45)
                bowed.bowPosition.set(0.14)
                bowed.decay.set(4.0)
                bowed.brightness.set(0.5)

                // ~0.7 seconds at 44100 Hz so low cello frequencies have plenty of cycles to settle.
                val (detected, confidence) = measurePitchHz(bowed, 4000)
                val steady = runBlocks(bowed, 500)
                val level = rms(steady)
                assertTrue(
                    confidence > 0.5,
                    "Expected confident pitch at $freq Hz (vel=$bowVel): detected=$detected Hz, conf=$confidence, rms=$level"
                )
                val cents = abs(1200.0 * log2(detected / freq))
                assertTrue(
                    cents < 25.0,
                    "Expected pitch within 25 cents of $freq Hz (vel=$bowVel), got $detected Hz ($cents cents, conf=$confidence, rms=$level)"
                )
                assertTrue(level in 0.02..1.0, "Expected healthy bowed level at $freq Hz, got $level")
            }
        }
    }

    @Test
    fun testBowLiftRingsOutVsStationaryBowDamps() {
        fun setupBowed(): BowedString {
            val bowed = BowedString()
            bowed.frequency.set(220.0)
            bowed.bowVelocity.set(0.5)
            bowed.bowPressure.set(0.5)
            bowed.decay.set(4.0)
            runBlocks(bowed, 2000) // ~0.36s build up
            return bowed
        }

        // Case 1: Lift bow (pressure = 0, velocity = 0) -> rings out slowly.
        val lifted = setupBowed()
        lifted.bowPressure.set(0.0)
        lifted.bowVelocity.set(0.0)
        val liftedTail = runBlocks(lifted, 1200) // ~0.22s
        val liftedRms = rms(liftedTail, liftedTail.size / 2)

        // Case 2: Keep bow pressed (pressure = 0.5) with velocity = 0 -> damps quickly.
        val stopped = setupBowed()
        stopped.bowVelocity.set(0.0)
        val stoppedTail = runBlocks(stopped, 1200)
        val stoppedRms = rms(stoppedTail, stoppedTail.size / 2)

        assertTrue(liftedRms > 0.01, "Lifted bow should ring out, got RMS $liftedRms")
        assertTrue(
            stoppedRms < liftedRms * 0.25,
            "Stationary pressed bow should damp string much faster: stopped=$stoppedRms vs lifted=$liftedRms"
        )
    }

    @Test
    fun testPizzicatoAndFingerDamping() {
        val bowed = BowedString()
        bowed.frequency.set(220.0)
        bowed.bowPressure.set(0.0)
        bowed.bowVelocity.set(0.0)
        bowed.decay.set(4.0)

        // Inject a short 1-period noise burst directly via input port.
        val random = Random(42)
        val burstBlocks = 25 // 200 frames ≈ 1 period at 220 Hz
        val inputValues = bowed.input.getValues()
        repeat(burstBlocks) {
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                inputValues[i] = (random.nextFloat() - 0.5f) * 0.4f
            }
            bowed.generate()
        }
        bowed.input.set(0.0)

        val ringSamples = runBlocks(bowed, 1000)
        val ringRms = rms(ringSamples)
        assertTrue(ringRms > 0.01, "Plucked string should ring out, got $ringRms")

        // Engage finger damping to choke the vibrating string.
        bowed.fingerDamping.set(1.0)
        val dampedSamples = runBlocks(bowed, 400) // ~72ms
        val dampedRms = rms(dampedSamples, dampedSamples.size / 2)
        assertTrue(
            dampedRms < ringRms * 0.05,
            "Finger damping should mute string quickly: damped=$dampedRms vs ring=$ringRms"
        )
    }

    @Test
    fun testAutoDisableWaitsWhileBowingAndDisablesAfterStop() {
        val bowed = BowedString()
        bowed.setupAutoDisable()
        assertFalse(bowed.isEnabled)

        bowed.isEnabled = true
        bowed.frequency.set(220.0)
        bowed.bowVelocity.set(0.5)
        bowed.bowPressure.set(0.5)
        bowed.decay.set(0.1)

        repeat(1000) {
            bowed.generate()
        }
        assertTrue(bowed.isEnabled, "BowedString should stay enabled while bowing")

        // Stop bow and wait for short decay to fall below threshold.
        bowed.bowVelocity.set(0.0)
        bowed.bowPressure.set(0.0)
        repeat(3000) {
            if (bowed.isEnabled) bowed.generate()
        }
        assertFalse(bowed.isEnabled, "BowedString should auto-disable after becoming quiet")
    }

    @Test
    fun testBowVelocityReversalAndPressureRange() {
        val bowed = BowedString()
        bowed.frequency.set(293.66) // D4
        bowed.bowPosition.set(0.14)
        bowed.decay.set(3.0)
        bowed.brightness.set(0.5)

        // Slow bow, light pressure should still speak cleanly.
        bowed.bowVelocity.set(0.15)
        bowed.bowPressure.set(0.2)
        val lightSamples = runBlocks(bowed, 3000)
        val lightRms = rms(lightSamples, lightSamples.size / 2)
        assertTrue(lightRms > 0.003, "Light/slow bow should speak cleanly, got $lightRms")

        // Reverse bow direction smoothly (crossing zero as a real bow or XY pad does).
        for (step in 1..20) {
            val t = step / 20.0
            bowed.bowVelocity.set(0.15 + ((-0.7 - 0.15) * t))
            bowed.bowPressure.set(0.2 + ((0.55 - 0.2) * t))
            runBlocks(bowed, 30)
        }
        val (detected, confidence) = measurePitchHz(bowed, 3000)
        val steady = runBlocks(bowed, 500)
        val level = rms(steady)
        val cents = abs(1200.0 * log2(detected / 293.66))
        val mag1 = dftMagnitude(steady, 293.66, bowed.frameRate)
        val mag2 = dftMagnitude(steady, 587.33, bowed.frameRate)
        val mag3 = dftMagnitude(steady, 880.98, bowed.frameRate)
        assertTrue(
            confidence > 0.5,
            "Reversed bow should re-lock cleanly: detected=$detected Hz ($cents cents), conf=$confidence, rms=$level, m1=$mag1, m2=$mag2, m3=$mag3"
        )
        assertTrue(
            cents < 25.0,
            "Reversed bow pitch error too high: $detected Hz ($cents cents), m1=$mag1, m2=$mag2, m3=$mag3"
        )
    }

    @Test
    fun testLoudPlayingPeakAndExtremeScratchPressure() {
        val bowed = BowedString()
        bowed.frequency.set(440.0)
        bowed.bowPosition.set(0.14)
        bowed.decay.set(4.0)
        bowed.brightness.set(0.55)

        // Loud normal playing: peak should be strong and under ~1.0.
        bowed.bowVelocity.set(0.85)
        bowed.bowPressure.set(0.55)
        val loudSamples = runBlocks(bowed, 2000)
        var peak = 0.0f
        for (s in loudSamples) peak = maxOf(peak, abs(s))
        assertTrue(peak in 0.4f..1.0f, "Expected loud playing peak just under 1.0, got $peak")

        // Extreme scratchy pressure should stay finite and bounded.
        bowed.bowVelocity.set(0.4)
        bowed.bowPressure.set(2.8)
        val extremeSamples = runBlocks(bowed, 1000)
        var extremePeak = 0.0f
        for (s in extremeSamples) extremePeak = maxOf(extremePeak, abs(s))
        assertTrue(extremePeak in 0.05f..1.5f, "Extreme pressure peak out of bounds: $extremePeak")
    }
}
