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

package com.softsynth.ksyn.instruments

import com.softsynth.ksyn.KSyn
import com.softsynth.ksyn.engine.SynthesisEngine
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.UnitGenerator
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestPianoInstrument {

    private class Recorder : UnitGenerator() {
        val input = UnitInputPort("Input")
        val samples = ArrayList<Float>()

        init {
            addPort(input)
        }

        override fun generate() {
            for (v in input.getValues()) {
                assertTrue(v.isFinite(), "Sample must stay finite")
                samples.add(v)
            }
        }
    }

    private class Player(numVoices: Int = 4, resonance: Double = 1.0) {
        val engine = (KSyn.createSynthesizer() as SynthesisEngine).also { it.start() }
        val piano = PianoInstrument(engine, numVoices)
        private val recorder = Recorder()

        init {
            engine.add(piano)
            engine.add(recorder)
            piano.getOutputPort().connect(recorder.input)
            piano.resonance.set(resonance)
            recorder.start()
        }

        fun noteOn(pitch: Int, amplitude: Double) =
            piano.noteOn(pitch, pitch.toDouble(), amplitude, TimeStamp(engine.currentTime))

        fun noteOff(pitch: Int) = piano.noteOff(pitch, TimeStamp(engine.currentTime))

        fun setPort(name: String, value: Double) = (piano.getPortByName(name) as UnitInputPort).set(value)

        /** @return the sound made during this time */
        fun advance(seconds: Double): List<Float> {
            val start = recorder.samples.size
            val targetFrame = engine.frameCount + (seconds * engine.frameRate).toLong()
            runBlocking { while (engine.frameCount < targetFrame) engine.generateNextBuffer() }
            return recorder.samples.subList(start, recorder.samples.size).toList()
        }

        fun numEnabled(): Int = piano.voices.count { it.getUnitGenerator().isEnabled }
    }

    private fun decibels(samples: List<Float>): Double =
        20.0 * log10(sqrt(samples.sumOf { it.toDouble() * it } / samples.size) + 1.0e-12)

    /** Press a key without a sound, then play a short note. @return level of what is left, compared to the note */
    private fun sympathy(heldPitch: Int, shortPitch: Int, resonance: Double, isReleased: Boolean = false): Double {
        val player = Player(resonance = resonance)
        player.noteOn(heldPitch, 0.0)
        player.advance(0.1)
        if (isReleased) player.noteOff(heldPitch)
        player.noteOn(shortPitch, 0.8)
        val note = decibels(player.advance(0.3))
        player.noteOff(shortPitch)
        player.advance(0.4)
        return decibels(player.advance(0.2)) - note
    }

    @Test
    fun testHeldStringRingsInSympathy() {
        val octave = sympathy(48, 60, 1.0)
        assertTrue(octave > -45.0, "Octave should be heard, but is $octave dB")
        assertTrue(octave < -20.0, "Octave should be much quieter than the note, but is $octave dB")

        val unrelated = sympathy(48, 61, 1.0)
        assertTrue(unrelated < octave - 10.0, "Unrelated note is $unrelated dB and the octave is $octave dB")

        val weaker = sympathy(48, 60, 0.5)
        assertTrue(weaker < octave - 3.0, "Should follow the resonance, $weaker and $octave dB")

        val off = sympathy(48, 60, 0.0)
        assertTrue(off < -75.0, "Should be silent with no resonance, but is $off dB")
    }

    @Test
    fun testDampedStringDoesNotRing() {
        val damped = sympathy(48, 60, 1.0, isReleased = true)
        assertTrue(damped < -75.0, "Should be silent, but is $damped dB")
    }

    @Test
    fun testSingleNoteIsNotChanged() {
        fun play(resonance: Double) = Player(resonance = resonance).run { noteOn(48, 0.7); advance(0.5) }
        assertEquals(play(0.0), play(1.0))
    }

    @Test
    fun testStaysStableInTheWorstCase() {
        // Perfect octaves with no stiffness share as many partials as possible.
        val player = Player(numVoices = 16)
        player.setPort("SustainPedal", 1.0)
        player.setPort("Stiffness", 0.0)
        player.setPort("Detune", 0.0)
        player.setPort("Brightness", 1.0)
        player.setPort("Decay", 3.0)
        player.advance(0.1)
        // Four voices for each octave.
        for (i in 0 until 16) {
            val pitch = 24 + (12 * (i % 4))
            player.piano.noteOn(i, pitch.toDouble(), 1.0, TimeStamp(player.engine.currentTime))
        }
        player.advance(0.5)
        var last = decibels(player.advance(2.0))
        repeat(5) {
            val level = decibels(player.advance(2.0))
            assertTrue(level < last, "Should always decay, but went from $last to $level dB")
            last = level
        }
    }

    @Test
    fun testRepeatedNotesDoNotBuildUp() {
        fun play(resonance: Double): Float {
            val player = Player(numVoices = 8, resonance = resonance)
            player.setPort("SustainPedal", 1.0)
            var peak = 0.0f
            repeat(20) {
                for (pitch in listOf(36, 48, 55, 60)) player.noteOn(pitch, 0.8)
                peak = maxOf(peak, player.advance(0.2).maxOf { abs(it) })
            }
            return peak
        }

        val without = play(0.0)
        val with = play(1.0)
        assertTrue(with < 1.5f * without, "Peak is $with with resonance and $without without it")
    }

    @Test
    fun testVoicesAreDisabledWhenTheKeysAreReleased() {
        val player = Player()
        player.noteOn(48, 0.0)
        player.noteOn(60, 0.5)
        player.advance(1.0)
        assertEquals(2, player.numEnabled(), "A silent string must keep running while its key is held")
        player.noteOff(48)
        player.noteOff(60)
        player.advance(1.5)
        assertEquals(0, player.numEnabled())
    }

    @Test
    fun testVoicesAreDisabledWithThePedalDown() {
        val player = Player()
        player.setPort("SustainPedal", 1.0)
        player.setPort("Decay", 0.1)
        for (pitch in listOf(72, 76, 79, 84)) {
            player.noteOn(pitch, 0.8)
            player.advance(0.05)
            player.noteOff(pitch)
        }
        player.advance(6.0)
        assertEquals(0, player.numEnabled(), "Strings that are quiet should not keep each other running")
    }

    @Test
    fun testPresetsKeepTheResonance() {
        val player = Player(resonance = 0.3)
        player.piano.usePreset(1)
        player.advance(0.1)
        assertEquals(0.3f, player.piano.resonance.get(0))
        assertFalse(player.piano.getPortByName("Resonance") == null)
    }
}
