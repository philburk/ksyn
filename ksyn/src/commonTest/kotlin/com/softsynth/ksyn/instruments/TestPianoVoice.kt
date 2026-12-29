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
import com.softsynth.ksyn.dsp.DispersionFilter
import com.softsynth.ksyn.engine.SynthesisEngine
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.math.AudioMath
import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestPianoVoice {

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

    /** Plays one voice and records it. */
    private class Player {
        val engine = (KSyn.createSynthesizer() as SynthesisEngine).also { it.start() }
        val voice = PianoVoice()
        private val recorder = Recorder()

        init {
            engine.add(voice)
            engine.add(recorder)
            voice.getOutputPort().connect(recorder.input)
            recorder.start()
        }

        fun noteOn(pitch: Double, amplitude: Double = 0.6, delay: Double = 0.0) =
            voice.noteOn(pitch, amplitude, TimeStamp(engine.currentTime + delay))

        fun noteOff() = voice.noteOff(TimeStamp(engine.currentTime))

        /** @return the sound made during this time */
        fun advance(seconds: Double): List<Float> = runBlocking {
            val start = recorder.samples.size
            val targetFrame = engine.frameCount + (seconds * engine.frameRate).toLong()
            while (engine.frameCount < targetFrame) engine.generateNextBuffer()
            recorder.samples.subList(start, recorder.samples.size).toList()
        }
    }

    private fun rms(samples: List<Float>): Double =
        sqrt(samples.sumOf { it.toDouble() * it } / samples.size.coerceAtLeast(1))

    private fun decibels(ratio: Double): Double = 20.0 * log10(ratio)

    private fun magnitude(samples: List<Float>, frequency: Double): Double {
        var real = 0.0
        var imaginary = 0.0
        for (n in samples.indices) {
            val sample = samples[n] * (0.5 - (0.5 * cos(2.0 * PI * n / samples.size)))
            val angle = 2.0 * PI * frequency * n / FRAME_RATE
            real += sample * cos(angle)
            imaginary += sample * sin(angle)
        }
        return hypot(real, imaginary)
    }

    /** @return level in dB of a partial relative to the fundamental */
    private fun partialLevel(samples: List<Float>, pitch: Double, partial: Int): Double {
        val fundamental = AudioMath.pitchToFrequency(pitch)
        val inharmonicity = PianoPlayerControl.inharmonicityAt(pitch)
        val frequency = DispersionFilter.partialFrequency(fundamental, partial, inharmonicity)
        return decibels(magnitude(samples, frequency) / magnitude(samples, fundamental))
    }

    @Test
    fun testLoudNotesAreBrighter() {
        // The highest notes have very few partials.
        for ((pitch, partial) in listOf(36.0 to 12, 60.0 to 4, 84.0 to 2)) {
            val soft = Player().run { noteOn(pitch, 0.2); advance(0.2) }
            val loud = Player().run { noteOn(pitch, 0.9); advance(0.2) }
            assertTrue(rms(loud) > 4.0 * rms(soft), "Pitch $pitch should be louder")
            val change = partialLevel(loud, pitch, partial) - partialLevel(soft, pitch, partial)
            assertTrue(change > 4.0, "Partial $partial of pitch $pitch should be stronger, but changed by $change dB")
        }
    }

    /** @return average distance in dB between the level of a partial and a steady decay */
    private fun wobble(windows: List<List<Float>>, frequency: Double): Double {
        val levels = windows.map { decibels(magnitude(it, frequency)) }
        val middle = (levels.size - 1) / 2.0
        val average = levels.average()
        val slope = levels.withIndex().sumOf { (i, v) -> (i - middle) * (v - average) } /
                levels.indices.sumOf { (it - middle) * (it - middle) }
        return sqrt(levels.withIndex().map { (i, v) -> v - average - (slope * (i - middle)) }.map { it * it }.average())
    }

    @Test
    fun testPartialsEvolve() {
        // The partials of one simple waveguide would decay steadily, which sounds dull.
        for (pitch in listOf(36.0, 48.0, 60.0)) {
            val windows = Player().run {
                noteOn(pitch)
                advance(0.1)
                List(11) { advance(0.25) }
            }
            val fundamental = AudioMath.pitchToFrequency(pitch)
            val inharmonicity = PianoPlayerControl.inharmonicityAt(pitch)
            val average = (2..8).map {
                wobble(windows, DispersionFilter.partialFrequency(fundamental, it, inharmonicity))
            }.average()
            assertTrue(average > 1.0, "Partials of pitch $pitch should evolve, but only changed by $average dB")
        }
    }

    @Test
    fun testLowNotesStartGradually() {
        // A plucked string would be loudest at the start.
        val sound = Player().run { noteOn(24.0); advance(0.2) }
        fun level(from: Double, to: Double) =
            decibels(rms(sound.subList((from * FRAME_RATE).toInt(), (to * FRAME_RATE).toInt())))
        val rise = level(0.02, 0.2) - level(0.0, 0.005)
        assertTrue(rise > 6.0, "Should get louder after the start, but changed by $rise dB")
    }

    @Test
    fun testHighNotesDecayInTwoStages() {
        for (pitch in listOf(72.0, 84.0)) {
            val levels = Player().run {
                noteOn(pitch)
                List(12) { decibels(rms(advance(0.2))) }
            }
            val early = levels[0] - levels[2]
            val late = levels[9] - levels[11]
            assertTrue(early > 2.0 * late, "Pitch $pitch should slow down, but fell by $early and then $late dB")
        }
    }

    @Test
    fun testLongitudinalWavesGrowFasterThanTheNote() {
        fun levels(amplitude: Double): Pair<Double, Double> {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            engine.start()
            val voice = PianoVoice()
            val note = Recorder()
            val waves = Recorder()
            for (unit in listOf(voice, note, waves)) engine.add(unit)
            voice.getOutputPort().connect(note.input)
            voice.longitudinal.output.connect(waves.input)
            note.start()
            waves.start()
            voice.noteOn(36.0, amplitude, TimeStamp(0.0))
            runBlocking { while (engine.currentTime < 0.4) engine.generateNextBuffer() }
            return decibels(rms(note.samples)) to decibels(rms(waves.samples))
        }

        val (softNote, softWaves) = levels(0.3)
        val (loudNote, loudWaves) = levels(0.9)
        assertTrue(loudWaves - softWaves > 1.5 * (loudNote - softNote), "Should follow the square of the motion")
        assertTrue(loudWaves < loudNote - 12.0, "Should be much quieter than the note")
    }

    @Test
    fun testMiddleNotesAreNotPlucked() {
        // A plucked string has strong upper partials. The soft hammer of a piano does not make them.
        for (pitch in listOf(60.0, 72.0, 84.0)) {
            val sound = Player().run { noteOn(pitch, 0.6); advance(0.2) }
            val level = partialLevel(sound, pitch, 4)
            assertTrue(level < -8.0, "Partial 4 of pitch $pitch is too strong, $level dB")
        }
    }

    @Test
    fun testNeighboringNotesHaveSimilarLoudness() {
        val levels = (24..84 step 3).map { pitch ->
            pitch to Player().run { noteOn(pitch.toDouble()); rms(advance(0.3)) }
        }
        for ((first, second) in levels.zipWithNext()) {
            val difference = decibels(second.second / first.second)
            assertTrue(abs(difference) < 4.0, "Pitch ${first.first} to ${second.first} changes by $difference dB")
        }
    }

    @Test
    fun testLowNotesRingLonger() {
        fun drop(pitch: Double): Double = Player().run {
            noteOn(pitch)
            val early = rms(advance(0.3))
            advance(1.0)
            decibels(early / rms(advance(0.3)))
        }
        val bass = drop(30.0)
        val middle = drop(60.0)
        val treble = drop(84.0)
        assertTrue(bass < middle && middle < treble, "Decay in dB was $bass, $middle, $treble")
    }

    @Test
    fun testDampersStopTheSoundUnlessThePedalIsDown() {
        fun levelAfterRelease(pitch: Double, pedal: Double): Double = Player().run {
            voice.sustainPedal.set(pedal)
            noteOn(pitch)
            val held = rms(advance(0.3))
            noteOff()
            advance(0.4)
            decibels(rms(advance(0.1)) / held + 1.0e-10)
        }
        val damped = levelAfterRelease(48.0, pedal = 0.0)
        val pedaled = levelAfterRelease(48.0, pedal = 1.0)
        assertTrue(damped < -50.0, "The damper should stop the string, got $damped dB")
        assertTrue(pedaled > -20.0, "The pedal should let the string ring, got $pedaled dB")
    }

    @Test
    fun testReleasingThePedalDampsTheString() {
        val player = Player()
        player.voice.sustainPedal.set(1.0)
        player.noteOn(48.0)
        player.advance(0.3)
        player.noteOff()
        assertTrue(rms(player.advance(0.3)) > 0.001)
        player.voice.sustainPedal.set(0.0)
        player.advance(0.4)
        assertTrue(rms(player.advance(0.1)) < 0.0002)
    }

    @Test
    fun testVoiceDisablesItselfAndPlaysAgain() {
        val player = Player()
        // Schedule the note late enough that a voice enabled early would have disabled itself.
        player.noteOn(60.0, delay = 1.0)
        player.advance(0.9)
        assertTrue(rms(player.advance(0.4)) > 0.002, "A scheduled note should sound")
        player.noteOff()
        player.advance(1.5)
        assertFalse(player.voice.isEnabled, "The voice should disable itself")
        player.noteOn(72.0)
        assertTrue(rms(player.advance(0.3)) > 0.002, "The voice should play again")
    }

    @Test
    fun testStolenVoiceDoesNotClick() {
        fun largestStep(samples: List<Float>): Float = samples.zipWithNext { a, b -> abs(b - a) }.max()

        val player = Player()
        player.noteOn(40.0, 0.9)
        val ringing = player.advance(0.5).takeLast(8000)
        // A very quiet note takes the string from a loud one.
        player.noteOn(43.0, 0.01)
        val stolen = player.advance(0.2)
        assertTrue(
            largestStep(stolen) < 1.5f * largestStep(ringing),
            "Stealing made a step of ${largestStep(stolen)} but ringing made ${largestStep(ringing)}"
        )
        assertTrue(rms(stolen.takeLast(4000)) < 0.1 * rms(ringing), "The old note should be gone")
    }

    private companion object {
        const val FRAME_RATE = 44100.0
    }
}
