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

package com.softsynth.ksyn

import com.softsynth.ksyn.engine.SynthesisEngine
import com.softsynth.ksyn.instruments.KSynInstrumentLibrary
import com.softsynth.ksyn.unitgen.LineOut
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestRhythmPattern {
    private val synth = (KSyn.createSynthesizer() as SynthesisEngine).also { it.start() }

    /** @return the loudest sample */
    private fun advance(seconds: Double): Float = runBlocking {
        val end = synth.currentTime + seconds
        var peak = 0.0f
        while (synth.currentTime < end) {
            for (v in synth.renderBuffer()) peak = maxOf(peak, abs(v))
        }
        peak
    }

    private fun createPattern(): RhythmPattern {
        val lineOut = LineOut()
        synth.add(lineOut)
        lineOut.start()
        return RhythmPattern(synth, lineOut.input)
    }

    private fun recordSteps(tempo: Int, seconds: Double): List<Pair<Int, Double>> {
        val steps = ArrayList<Pair<Int, Double>>()
        val sequencer = StepSequencer(synth, 32) { step, time ->
            assertTrue(synth.currentTime - time < 0.001, "Step should be played on time")
            steps.add(step to time)
        }
        sequencer.tempo = tempo
        sequencer.start()
        advance(seconds)
        sequencer.stop()
        return steps
    }

    @Test
    fun testStepsAreSixteenthNotes() {
        for ((tempo, expected) in listOf(40 to 0.375, 120 to 0.125, 240 to 0.0625)) {
            val steps = recordSteps(tempo, 40 * expected)
            assertTrue(steps.size in 39..41, "There were ${steps.size} steps")
            steps.forEachIndexed { i, (step, _) -> assertEquals(i % 32, step) }
            for ((a, b) in steps.zipWithNext()) assertEquals(expected, b.second - a.second, 1.0e-9)
        }
    }

    @Test
    fun testTempoIsLimited() {
        val sequencer = StepSequencer(synth, 32) { _, _ -> }
        assertEquals(120, sequencer.tempo)
        sequencer.tempo = 10
        assertEquals(40, sequencer.tempo)
        sequencer.tempo = 1000
        assertEquals(240, sequencer.tempo)
    }

    @Test
    fun testStopAndStartAgain() {
        val steps = ArrayList<Int>()
        val sequencer = StepSequencer(synth, 32) { step, _ -> steps.add(step) }
        assertEquals(-1, sequencer.currentStep)
        sequencer.start()
        advance(0.6)
        assertEquals(steps.last(), sequencer.currentStep)
        assertTrue(steps.size >= 4)

        sequencer.stop()
        assertFalse(sequencer.isRunning)
        assertEquals(-1, sequencer.currentStep)
        val count = steps.size
        // Start before the step that was already scheduled.
        sequencer.start()
        advance(0.2)
        assertEquals(listOf(0, 1), steps.drop(count), "Should start again from the beginning, only once")
        sequencer.stop()
    }

    @Test
    fun testOnlySelectedStepsPlay() {
        val pattern = createPattern()
        pattern.clear()
        pattern.sequencer.start()
        assertEquals(0.0f, advance(1.0), "An empty pattern should be silent")
        pattern.sequencer.stop()

        pattern.rows[0].steps[4] = true // half a second after the start
        pattern.sequencer.start()
        assertEquals(0.0f, advance(0.5))
        assertTrue(advance(0.1) > 0.02f, "Should hear the drum")
        pattern.sequencer.stop()
    }

    @Test
    fun testEveryInstrumentPlays() {
        val pattern = createPattern()
        pattern.clear()
        val row = pattern.rows[0]
        row.steps[0] = true
        for (index in RhythmInstrument.ALL.indices.reversed()) {
            row.useInstrument(index)
            assertEquals(index, row.instrumentIndex)
            pattern.sequencer.start()
            assertTrue(advance(0.2) > 0.005f, "${row.rhythmInstrument.name} should be heard")
            pattern.sequencer.stop()
        }
    }

    @Test
    fun testFullGridDoesNotClip() {
        val pattern = createPattern()
        for (row in pattern.rows) for (step in row.steps.indices) row.steps[step] = true
        pattern.sequencer.start()
        val peak = advance(4.0)
        assertTrue(peak < 1.0f, "Peak is $peak")
    }

    @Test
    fun testClearKeepsTheDrums() {
        val pattern = createPattern()
        assertTrue(pattern.rows.any { row -> row.steps.any { it } }, "Should start with a pattern")
        pattern.rows[1].useInstrument(9)
        pattern.clear()
        assertFalse(pattern.rows.any { row -> row.steps.any { it } })
        assertEquals(9, pattern.rows[1].instrumentIndex)
    }

    @Test
    fun testMelodicAndRhythmInstrumentsAreSeparate() {
        val melodic = KSynInstrumentLibrary.voiceDescriptions.map { it.name }
        val rhythm = KSynInstrumentLibrary.rhythmVoiceDescriptions.map { it.name }
        assertEquals(listOf("Drum", "DrumWoodFM", "NoiseHit"), rhythm)
        assertTrue(melodic.intersect(rhythm.toSet()).isEmpty())
    }

    @Test
    fun testEveryRhythmPresetIsInTheMenu() {
        for (description in KSynInstrumentLibrary.rhythmVoiceDescriptions) {
            for (index in description.presetNames.indices) {
                assertTrue(
                    RhythmInstrument.ALL.any { it.description.name == description.name && it.presetIndex == index },
                    "${description.presetNames[index]} is missing",
                )
            }
        }
    }
}
