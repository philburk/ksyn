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
import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.engine.SynthesisEngine
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import kotlinx.coroutines.runBlocking
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TestBowedStringVoice {

    private class Recorder : UnitGenerator() {
        val input = UnitInputPort("Input")
        val samples = ArrayList<Float>()

        init {
            addPort(input)
        }

        override fun generate() {
            val values = input.getValues()
            for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
                val v = values[i]
                assertTrue(v.isFinite(), "Sample must stay finite")
                samples.add(v)
            }
        }
    }

    private fun advance(engine: SynthesisEngine, seconds: Double) = runBlocking {
        val targetFrame = engine.frameCount + (seconds * engine.frameRate).toLong()
        while (engine.frameCount < targetFrame) {
            engine.generateNextBuffer()
        }
    }

    private fun rms(samples: List<Float>, startFrame: Int = 0, endFrame: Int = samples.size): Double {
        var sumSq = 0.0
        val count = (endFrame - startFrame).coerceAtLeast(1)
        for (i in startFrame until endFrame) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / count)
    }

    @Test
    fun testAllPresetsSpeakAndAutoDisable() {
        val testNotes = listOf(69.0, 57.0, 48.0, 36.0) // Violin, Viola, Cello, DoubleBass
        for (presetIndex in 0 until BowedStringVoice.presetNames.size) {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            val voice = BowedStringVoice()
            val recorder = Recorder()

            engine.add(voice)
            engine.add(recorder)
            voice.getOutputPort().connect(recorder.input)
            voice.usePreset(presetIndex)
            recorder.start()

            voice.noteOn(testNotes[presetIndex], 0.6, TimeStamp(engine.currentTime), Articulation.TENUTO)
            advance(engine, 0.4)
            val activeRms = rms(recorder.samples, recorder.samples.size / 2, recorder.samples.size)
            assertTrue(
                activeRms > 0.01,
                "Preset ${BowedStringVoice.presetNames[presetIndex]} should sound cleanly, got RMS $activeRms"
            )

            voice.noteOff(TimeStamp(engine.currentTime))
            // Use short decay to verify auto-disable completes cleanly.
            voice.decay.set(0.05)
            advance(engine, 0.8)
            assertFalse(
                voice.isEnabled,
                "Preset ${BowedStringVoice.presetNames[presetIndex]} should auto-disable after noteOff"
            )
            engine.stop()
        }
    }

    @Test
    fun testArticulationsBehavior() {
        fun renderArticulation(articulation: Articulation, seconds: Double, noteOffAt: Double? = null): List<Float> {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            val voice = BowedStringVoice()
            val recorder = Recorder()
            engine.add(voice)
            engine.add(recorder)
            voice.getOutputPort().connect(recorder.input)
            recorder.start()

            voice.noteOn(62.0, 0.6, TimeStamp(engine.currentTime), articulation)
            if (noteOffAt != null && noteOffAt < seconds) {
                advance(engine, noteOffAt)
                voice.noteOff(TimeStamp(engine.currentTime))
                advance(engine, seconds - noteOffAt)
            } else {
                advance(engine, seconds)
            }
            engine.stop()
            return recorder.samples
        }

        // Staccato damps itself even while key stays held.
        val staccato = renderArticulation(Articulation.STACCATO, 0.5)
        val staccatoEarly = rms(staccato, 1000, 6000)
        val staccatoLate = rms(staccato, 16000, staccato.size)
        assertTrue(staccatoEarly > 0.01, "Staccato should speak crisply early: $staccatoEarly")
        assertTrue(staccatoLate < staccatoEarly * 0.25, "Staccato should damp promptly: late=$staccatoLate vs early=$staccatoEarly")

        // Spiccato bounces off cleanly and decays naturally after the brief stroke.
        val spiccato = renderArticulation(Articulation.SPICCATO, 0.5)
        val spiccatoEarly = rms(spiccato, 800, 5000)
        val spiccatoLate = rms(spiccato, 16000, spiccato.size)
        assertTrue(spiccatoEarly > 0.01, "Spiccato should speak cleanly early: $spiccatoEarly")
        assertTrue(spiccatoLate < spiccatoEarly * 0.45, "Spiccato should fade after bounce: late=$spiccatoLate vs early=$spiccatoEarly")

        // Marcato has a strong initial accent hump followed by a sustained body.
        val marcato = renderArticulation(Articulation.MARCATO, 0.8)
        val marcatoAccent = rms(marcato, 6000, 12000)
        val marcatoBody = rms(marcato, 24000, marcato.size)
        assertTrue(marcatoBody > 0.02, "Marcato should sustain a body: $marcatoBody")
        assertTrue(marcatoAccent > marcatoBody * 1.15, "Marcato initial accent ($marcatoAccent) should exceed body ($marcatoBody)")

        // Pizzicato rings naturally even after quick noteOff.
        val pizzicato = renderArticulation(Articulation.PIZZICATO, 0.4, noteOffAt = 0.02)
        val pizzRms = rms(pizzicato, 500, 12000)
        assertTrue(pizzRms > 0.005, "Pizzicato should ring out after quick noteOff: $pizzRms")

        // Normal is the first enum entry and sustains cleanly.
        assertEquals(0, Articulation.NORMAL.ordinal)
        val normal = renderArticulation(Articulation.NORMAL, 0.4)
        val normalRms = rms(normal, 8000, normal.size)
        assertTrue(normalRms > 0.02, "Normal articulation should sustain cleanly: $normalRms")

        // Son File swells gradually compared to Tenuto.
        val tenuto = renderArticulation(Articulation.TENUTO, 0.65)
        val sonFile = renderArticulation(Articulation.SON_FILE, 0.65)
        val sonEarly = rms(sonFile, 0, 5000)
        val sonLate = rms(sonFile, 20000, sonFile.size)
        val tenutoEarly = rms(tenuto, 0, 5000)
        assertTrue(sonEarly < tenutoEarly * 0.6, "Son File should start softer than Tenuto: son=$sonEarly vs tenuto=$tenutoEarly")
        assertTrue(sonLate > sonEarly * 2.0, "Son File should swell over time: late=$sonLate vs early=$sonEarly")

        // Mute is softer than Tenuto.
        val muted = renderArticulation(Articulation.MUTE, 0.4)
        val mutedRms = rms(muted, 8000, muted.size)
        val tenutoRms = rms(tenuto, 8000, 17000)
        assertTrue(mutedRms in 0.005..tenutoRms * 0.85, "Mute ($mutedRms) should be softer than Tenuto ($tenutoRms)")
    }

    @Test
    fun testRapidPizzicatoRetriggersCleanly() {
        val engine = KSyn.createSynthesizer() as SynthesisEngine
        val voice = BowedStringVoice()
        val recorder = Recorder()
        engine.add(voice)
        engine.add(recorder)
        voice.getOutputPort().connect(recorder.input)
        recorder.start()

        for (note in listOf(55.0, 57.0, 59.0, 60.0, 62.0)) {
            voice.noteOn(note, 0.7, TimeStamp(engine.currentTime), Articulation.PIZZICATO)
            advance(engine, 0.04)
        }
        assertTrue(rms(recorder.samples) > 0.005)
        engine.stop()
    }

    @Test
    fun testLibraryRegistrationAndPolyphonicArticulationBackwardsCompat() {
        val desc = KSynInstrumentLibrary.voiceDescriptions.find { it.name == "BowedString" }
        assertNotNull(desc, "BowedString should be registered in KSynInstrumentLibrary")
        assertEquals(listOf("Violin", "Viola", "Cello", "DoubleBass"), desc.presetNames.toList())

        val engine = KSyn.createSynthesizer() as SynthesisEngine
        val bowedVoices = Array<PitchedVoice>(2) { desc.createPitchedVoice() }
        val bowedInst = PolyphonicInstrument(engine, bowedVoices)
        val synthVoices = Array<PitchedVoice>(2) { SubtractiveSynthVoice() }
        val synthInst = PolyphonicInstrument(engine, synthVoices)

        engine.add(bowedInst)
        engine.add(synthInst)

        // Ensure both new and existing voices accept the articulation noteOn overload cleanly.
        bowedInst.noteOn(60, 60.0, 0.5, TimeStamp(engine.currentTime), Articulation.PIZZICATO)
        synthInst.noteOn(60, 60.0, 0.5, TimeStamp(engine.currentTime), Articulation.STACCATO)
        advance(engine, 0.1)
        bowedInst.noteOff(60, TimeStamp(engine.currentTime))
        synthInst.noteOff(60, TimeStamp(engine.currentTime))
        engine.stop()
    }
}
