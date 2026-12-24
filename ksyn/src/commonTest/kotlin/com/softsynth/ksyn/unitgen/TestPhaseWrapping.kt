/*
 * Copyright 2026 Phil Burk, Mobileer Inc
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

import com.softsynth.ksyn.KSyn
import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.engine.SynthesisEngine
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An oscillator's phase must stay between -1.0 and +1.0 or its waveform can blow up. */
class TestPhaseWrapping {

    private fun createOscillators(): List<UnitOscillator> = listOf(
        SineOscillator(),
        SineOscillatorPhaseModulated(),
        TriangleOscillator(),
        SawtoothOscillator(),
        SawtoothOscillatorBL(),
        SawtoothOscillatorDPW(),
        SquareOscillator(),
        SquareOscillatorBL(),
        PulseOscillator(),
        PulseOscillatorBL(),
        MorphingOscillatorBL(),
        ImpulseOscillator(),
        ImpulseOscillatorBL(),
    )

    private fun assertPhaseInRange(osc: UnitOscillator, message: String) {
        val phase = osc.phase.getValue(0)
        // The phase port is a Float, so a phase just below 1.0 can round up to 1.0.
        assertTrue(phase in -1.0f..1.0f, "${osc::class.simpleName} phase is $phase $message")
    }

    @Test
    fun testPhasePortSetOutOfRange() {
        // These are all exact as a Float and a whole number of cycles away from 0.25.
        for (startPhase in listOf(2.25, 4.25, 1000.25, -1.75, -5.75, -999.75)) {
            for (osc in createOscillators()) {
                osc.phase.set(0, startPhase)
                osc.generate()
                assertPhaseInRange(osc, "after starting at $startPhase")
            }
        }
    }

    @Test
    fun testSineIsUnchangedByWholeCyclesOfPhase() {
        for (startPhase in listOf(2.25, 4.25, 1000.25, -1.75, -5.75, -999.75)) {
            val reference = SineOscillator(441.0)
            val osc = SineOscillator(441.0)
            reference.phase.set(0, 0.25)
            osc.phase.set(0, startPhase)
            reference.generate()
            osc.generate()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                assertEquals(
                    reference.output.getValues()[i].toDouble(), osc.output.getValues()[i].toDouble(),
                    1.0e-6, "frame $i after starting at $startPhase"
                )
            }
        }
    }

    @Test
    fun testExtremeFrequencyModulation() {
        for (osc in createOscillators()) {
            val frequencies = osc.frequency.getValues()
            repeat(1000) { block ->
                for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                    // Swing far past the Nyquist frequency in both directions.
                    frequencies[i] = if (((block / 7) and 1) == 0) 1.0e6f / (i + 1) else -3.0e5f * (i + 1)
                }
                osc.generate()
                assertPhaseInRange(osc, "in block $block")
                if (osc is SineOscillator) {
                    assertTrue(
                        osc.output.getValues().all { abs(it) <= 1.0001f },
                        "${osc::class.simpleName} is too loud in block $block"
                    )
                }
            }
        }
    }

    @Test
    fun testImpulseRecoversFromVeryHighFrequency() {
        val osc = ImpulseOscillator()
        osc.synthesisEngine = (KSyn.createSynthesizer() as SynthesisEngine).apply { start() }
        val frameRate = osc.frameRate
        // Write to the buffer because set() would wait for the engine to run.
        val frequencies = osc.frequency.getValues()
        frequencies.fill((5.0 * frameRate).toFloat())
        repeat(100) { osc.generate() }

        // One impulse every 100 frames.
        frequencies.fill((frameRate / 100.0).toFloat())
        var impulses = 0
        repeat(1000 / Synthesizer.FRAMES_PER_BLOCK) {
            osc.generate()
            impulses += osc.output.getValues().count { it != 0.0f }
        }
        assertTrue(impulses in 9..11, "expected about 10 impulses, got $impulses")
    }

    @Test
    fun testSineGrainAtAnyRate() {
        for (rate in listOf(-1.0, -0.1, -3.0, 150.0, 1000.0, -1000.0)) {
            val source = GrainSourceSine()
            source.frameRate = 48000.0f
            source.setRate(rate)
            repeat(10000) { frame ->
                val value = source.next()
                assertTrue(abs(value) <= 1.0001f, "rate $rate gave $value in frame $frame")
            }
        }
    }

    @Test
    fun testNegativeRateInvertsSineGrain() {
        val forward = GrainSourceSine()
        val backward = GrainSourceSine()
        forward.setRate(1.0)
        backward.setRate(-1.0)
        repeat(1000) { frame ->
            assertEquals(-forward.next().toDouble(), backward.next().toDouble(), 1.0e-6, "frame $frame")
        }
    }
}
