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
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.math.AudioMath
import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestDrumVoice {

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

    /** Plays one drum and records it. */
    private class Player(preset: Int = TOM) {
        val engine = (KSyn.createSynthesizer() as SynthesisEngine).also { it.start() }
        val drum = DrumVoice()
        private val recorder = Recorder()

        init {
            engine.add(drum)
            engine.add(recorder)
            drum.usePreset(preset)
            drum.getOutputPort().connect(recorder.input)
            recorder.start()
        }

        fun noteOn(
            velocity: Double,
            delay: Double = 0.0,
            pitch: Double = PITCH,
            articulation: Articulation = Articulation.NORMAL,
        ) = drum.noteOn(pitch, velocity, TimeStamp(engine.currentTime + delay), articulation)

        /** @return the sound made during this time */
        fun advance(seconds: Double): List<Float> = runBlocking {
            val start = recorder.samples.size
            val targetFrame = engine.frameCount + (seconds * engine.frameRate).toLong()
            while (engine.frameCount < targetFrame) engine.generateNextBuffer()
            recorder.samples.subList(start, recorder.samples.size).toList()
        }
    }

    private fun rms(samples: List<Float>): Double = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

    private fun peak(samples: List<Float>): Float = samples.maxOf { abs(it) }

    /** Level of the changes between samples, relative to the level. Rises with the brightness. */
    private fun brightness(samples: List<Float>): Double = rms(samples.zipWithNext { a, b -> b - a }) / rms(samples)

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

    /** @return semitones between the lowest partial and the pitch of the note */
    private fun sharpness(samples: List<Float>): Double {
        val base = AudioMath.pitchToFrequency(PITCH)
        val frequencies = (-20..60).map { base * (1.0 + (0.005 * it)) }
        return 12.0 * log2(frequencies.maxBy { magnitude(samples, it) } / base)
    }

    @Test
    fun testHardHitsAreLouderAndBrighter() {
        for (preset in DrumVoice.presetNames.indices) {
            val soft = Player(preset).run { noteOn(0.2); advance(0.1) }
            val loud = Player(preset).run { noteOn(1.0); advance(0.1) }
            assertTrue(rms(loud) > 4.0 * rms(soft), "Preset $preset should be louder")
            assertTrue(brightness(loud) > 1.3 * brightness(soft), "Preset $preset should be brighter")
        }
    }

    @Test
    fun testHardStickIsBrighter() {
        fun play(hardness: Double) = Player().run { drum.hardness.set(hardness); noteOn(0.6); advance(0.1) }
        assertTrue(brightness(play(0.9)) > 1.3 * brightness(play(0.1)))
    }

    /** A few upper modes used to stand out when the tom was hit near the center. */
    @Test
    fun testTomDoesNotSqueakNearCenter() {
        for (position in listOf(0.0, 0.1, 0.2, 0.3)) {
            val sound = Player().run {
                drum.position.set(position)
                noteOn(0.6)
                advance(0.05) // skip the click of the stick
                advance(0.1)
            }
            val fundamental = magnitude(sound, AudioMath.pitchToFrequency(PITCH))
            val squeak = (70..300).maxOf { magnitude(sound, 10.0 * it) }
            val decibels = 20.0 * log10(squeak / fundamental)
            assertTrue(decibels < -26.0, "Highest upper partial is $decibels dB at position $position")
        }
    }

    @Test
    fun testHitsInAnyPlaceDoNotClip() {
        for (preset in DrumVoice.presetNames.indices) {
            for (pitch in listOf(32.0, 47.0, 60.0)) {
                for (position in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                    val level = Player(preset).run {
                        drum.position.set(position)
                        noteOn(1.0, pitch = pitch)
                        peak(advance(0.1))
                    }
                    val name = "${DrumVoice.presetNames[preset]} with pitch $pitch at $position"
                    assertTrue(level > 0.05f && level < 1.0f, "$name has a peak of $level")
                }
            }
        }
    }

    /** @return the attack and then the ringing after it */
    private fun playStroke(preset: Int, articulation: Articulation, velocity: Double = 0.6): Pair<List<Float>, List<Float>> =
        Player(preset).run {
            noteOn(velocity, articulation = articulation)
            val attack = advance(0.05)
            advance(0.2)
            attack to advance(0.1)
        }

    @Test
    fun testArticulations() {
        for (preset in DrumVoice.presetNames.indices) {
            val name = DrumVoice.presetNames[preset]
            val (normalAttack, normalRing) = playStroke(preset, Articulation.NORMAL)
            val (mutedAttack, mutedRing) = playStroke(preset, Articulation.MUTE)
            assertTrue(rms(mutedRing) < 0.2 * rms(normalRing), "$name should be stopped by the hand")
            assertTrue(rms(mutedAttack) > 0.5 * rms(normalAttack), "$name should still be heard when muted")

            val (slapAttack, slapRing) = playStroke(preset, Articulation.SNAP)
            assertTrue(brightness(slapAttack) > 1.3 * brightness(normalAttack), "$name slap should be brighter")
            if (preset == CONGA) {
                assertTrue(rms(slapRing) < 0.1 * rms(normalRing), "$name slap should be short")
            } else {
                assertTrue(rms(slapRing) > 0.3 * rms(normalRing), "$name rim shot should ring")
            }

            val (accentAttack, _) = playStroke(preset, Articulation.MARCATO)
            assertTrue(rms(accentAttack) > 1.2 * rms(normalAttack), "$name accent should be louder")
            assertEquals(normalAttack, playStroke(preset, Articulation.LEGATO).first, "$name should play the others as normal")
        }
    }

    @Test
    fun testArticulationsDoNotClip() {
        for (preset in DrumVoice.presetNames.indices) {
            for (articulation in listOf(Articulation.MUTE, Articulation.SNAP, Articulation.MARCATO)) {
                for (pitch in listOf(32.0, 47.0, 60.0)) {
                    val level = Player(preset).run {
                        noteOn(1.0, pitch = pitch, articulation = articulation)
                        peak(advance(0.1))
                    }
                    val name = "${DrumVoice.presetNames[preset]} $articulation with pitch $pitch"
                    assertTrue(level > 0.05f && level < 1.0f, "$name has a peak of $level")
                }
            }
        }
    }

    @Test
    fun testMutedHitStopsRingingDrum() {
        fun play(articulation: Articulation) = Player().run {
            noteOn(0.8)
            advance(0.1)
            noteOn(0.1, articulation = articulation)
            advance(0.2)
            rms(advance(0.1))
        }
        assertTrue(play(Articulation.MUTE) < 0.2 * play(Articulation.NORMAL))
    }

    @Test
    fun testLoudHitStartsSharpThenSettles() {
        val loud = Player().run { noteOn(1.0); advance(1.6) }
        val start = sharpness(loud.subList(0, 4000))
        val end = sharpness(loud.takeLast(16000))
        assertTrue(start > 1.0, "Started $start semitones sharp")
        assertTrue(abs(end) < 0.1, "Ended $end semitones sharp")

        val soft = Player().run { noteOn(0.2); advance(0.1) }
        assertTrue(abs(sharpness(soft)) < 0.3, "A soft hit should not glide")
    }

    @Test
    fun testLongLoudRollIsBounded() {
        for (preset in DrumVoice.presetNames.indices) {
            val player = Player(preset)
            for (i in 0 until 400) {
                player.noteOn(1.0)
                val level = peak(player.advance(0.05))
                assertTrue(level < 2.0f, "Preset $preset reached $level after $i hits")
            }
        }
    }

    @Test
    fun testHitAddsToRingingDrum() {
        val player = Player()
        player.noteOn(0.8)
        player.advance(0.5)
        val before = player.advance(0.01)
        player.noteOn(0.05)
        val after = player.advance(0.01)
        assertTrue(rms(after) > 0.5 * rms(before), "A soft hit should not stop the drum")
    }

    @Test
    fun testReleaseDoesNotStopTheSound() {
        fun play(isReleased: Boolean) = Player().run {
            noteOn(0.8)
            advance(0.05)
            if (isReleased) drum.noteOff(TimeStamp(engine.currentTime))
            advance(0.3)
        }
        assertEquals(play(false), play(true))
    }

    @Test
    fun testNewTuningDoesNotClick() {
        val player = Player()
        player.noteOn(0.8)
        player.advance(0.2)
        val ringing = player.advance(0.05).zipWithNext { a, b -> abs(b - a) }.max()
        player.noteOn(0.0, pitch = PITCH + 5.0) // silent hit
        val change = player.advance(0.05).zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue(change < 1.5f * ringing, "Jumped by $change but was moving by $ringing")
    }

    @Test
    fun testScheduledHitStartsOnTime() {
        val player = Player()
        player.noteOn(0.8, delay = 0.2)
        assertEquals(0.0f, peak(player.advance(0.19)))
        assertTrue(peak(player.advance(0.03)) > 0.05f)
    }

    @Test
    fun testDisabledWhenQuiet() {
        val player = Player(CONGA)
        assertFalse(player.drum.isEnabled)
        player.noteOn(0.8)
        player.advance(0.1)
        assertTrue(player.drum.isEnabled)
        player.advance(5.0)
        assertFalse(player.drum.isEnabled)
        assertEquals(0.0f, peak(player.advance(0.1)))
        player.noteOn(0.8)
        assertTrue(peak(player.advance(0.05)) > 0.05f, "Should play again")
    }

    @Test
    fun testInstrumentIsOneDrum() {
        val engine = KSyn.createSynthesizer()
        val instrument = DrumVoice.getVoiceDescription().createPolyphonicInstrument(engine, 8)
        assertEquals(1, instrument.voices.size)
    }

    companion object {
        private const val FRAME_RATE = 44100.0
        private const val PITCH = 47.0
        private val TOM = DrumVoice.presetNames.indexOf("MidTom")
        private val CONGA = DrumVoice.presetNames.indexOf("Conga")
    }
}
