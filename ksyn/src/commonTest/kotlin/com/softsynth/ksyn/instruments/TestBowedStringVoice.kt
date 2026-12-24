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
import com.softsynth.ksyn.unitgen.PlateReverb
import com.softsynth.ksyn.unitgen.TriangleOscillator
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TestBowedStringVoice {

    private class Recorder(numParts: Int = 1) : UnitGenerator() {
        val input = UnitInputPort(numParts, "Input")
        val samples = ArrayList<Float>()

        init {
            addPort(input)
        }

        override fun generate() {
            val values = input.getValues(0)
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
    fun testPureVoiceHasNoModalBodyPorts() {
        val voice = BowedStringVoice()
        assertNull(voice.getPortByName("BodySize"), "BowedStringVoice should not contain a ModalBody")
        assertNull(voice.getPortByName("Resonance"), "BowedStringVoice should not contain a ModalBody")
        assertNull(voice.getPortByName("BodyMix"), "BowedStringVoice should not contain a ModalBody")
        assertNotNull(voice.getPortByName("BowPosition"))
        assertNotNull(voice.getPortByName("Decay"))
        assertNotNull(voice.getPortByName("Brightness"))
    }

    @Test
    fun testAllPresetsSpeakAndAutoDisableOnBowedStringInstrument() {
        val testNotes = listOf(69.0, 57.0, 48.0, 36.0) // Violin, Viola, Cello, DoubleBass
        for (presetIndex in 0 until BowedStringVoice.presetNames.size) {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            engine.start()
            val instrument = BowedStringInstrument(engine, numStrings = 1)
            val recorder = Recorder()

            engine.add(instrument)
            engine.add(recorder)
            instrument.getOutputPort().connect(recorder.input)
            instrument.usePreset(presetIndex)
            recorder.start()

            instrument.noteOn(60, testNotes[presetIndex], 0.6, TimeStamp(engine.currentTime), Articulation.TENUTO)
            advance(engine, 0.4)
            val activeRms = rms(recorder.samples, recorder.samples.size / 2, recorder.samples.size)
            assertTrue(
                activeRms > 0.01,
                "Preset ${BowedStringVoice.presetNames[presetIndex]} should sound cleanly, got RMS $activeRms"
            )

            instrument.noteOff(60, TimeStamp(engine.currentTime))
            // Use short decay to verify string voice auto-disable completes cleanly.
            instrument.decay.set(0.05)
            advance(engine, 0.8)
            assertFalse(
                instrument.stringVoices[0].isEnabled,
                "String voice for preset ${BowedStringVoice.presetNames[presetIndex]} should auto-disable after noteOff"
            )
            assertTrue(
                instrument.modalBody.isEnabled,
                "Shared ModalBody should remain enabled while inactive string voices auto-disable"
            )
            engine.stop()
        }
    }

    @Test
    fun testArticulationsBehavior() {
        fun renderArticulation(articulation: Articulation, seconds: Double, noteOffAt: Double? = null): List<Float> {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            engine.start()
            val instrument = BowedStringInstrument(engine, numStrings = 1)
            // Set master amplitude to 1.0 to match single-voice direct output gain.
            instrument.amplitude.set(1.0)
            val recorder = Recorder()
            engine.add(instrument)
            engine.add(recorder)
            instrument.getOutputPort().connect(recorder.input)
            recorder.start()

            instrument.noteOn(62, 62.0, 0.6, TimeStamp(engine.currentTime), articulation)
            if (noteOffAt != null && noteOffAt < seconds) {
                advance(engine, noteOffAt)
                instrument.noteOff(62, TimeStamp(engine.currentTime))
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

        // Staccatissimo bounces off cleanly and decays naturally after the brief stroke.
        val staccatissimo = renderArticulation(Articulation.STACCATISSIMO, 0.5)
        val spiccatoEarly = rms(staccatissimo, 800, 5000)
        val spiccatoLate = rms(staccatissimo, 16000, staccatissimo.size)
        assertTrue(spiccatoEarly > 0.01, "Staccatissimo should speak cleanly early: $spiccatoEarly")
        assertTrue(spiccatoLate < spiccatoEarly * 0.45, "Staccatissimo should fade after bounce: late=$spiccatoLate vs early=$spiccatoEarly")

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

    /**
     * Play the same pitch four times and measure how far the level drops when each note starts.
     * @param gap seconds between the notes, or null if the notes are never turned off
     * @return the lowest level near the start of each repeated note, relative to the previous note
     */
    private fun measureDips(
        presetIndex: Int,
        pitch: Double,
        articulation: Articulation,
        gap: Double? = null,
    ): List<Double> {
        val engine = KSyn.createSynthesizer() as SynthesisEngine
        engine.start()
        val instrument = BowedStringInstrument(engine)
        val recorder = Recorder()
        engine.add(instrument)
        engine.add(recorder)
        instrument.getOutputPort().connect(recorder.input)
        instrument.usePreset(presetIndex)
        recorder.start()

        val beat = 0.5
        val starts = mutableListOf<Int>()
        repeat(4) {
            starts.add(recorder.samples.size)
            instrument.noteOn(pitch.toInt(), pitch, 0.8, TimeStamp(engine.currentTime), articulation)
            advance(engine, beat - (gap ?: 0.0))
            if (gap != null) {
                instrument.noteOff(pitch.toInt(), TimeStamp(engine.currentTime))
                advance(engine, gap)
            }
        }
        engine.stop()

        val rate = engine.frameRate.toDouble()
        val window = (0.02 * rate).toInt()
        return starts.drop(1).map { start ->
            val noteEnd = start - ((gap ?: 0.0) * rate).toInt()
            val steady = rms(recorder.samples, noteEnd - (0.2 * rate).toInt(), noteEnd - window)
            val lowest = (0 until (0.1 * rate).toInt() step 100).minOf {
                rms(recorder.samples, start + it, start + it + window)
            }
            // The new note must reach full level again.
            val restored = rms(recorder.samples, start + (0.25 * rate).toInt(), start + (0.4 * rate).toInt())
            assertTrue(restored > steady * 0.6, "Repeated note should sound: $restored vs $steady")
            lowest / steady
        }
    }

    /** Repeated notes used to sound like one long note because the bow never stopped. */
    @Test
    fun testRepeatedNotesAreSeparate() {
        val pitches = listOf(67.0, 67.0, 55.0, 43.0) // Violin, Viola, Cello, DoubleBass
        for (presetIndex in pitches.indices) {
            val name = BowedStringVoice.presetNames[presetIndex]
            for (gap in listOf(null, 0.0, 0.05)) {
                val dips = measureDips(presetIndex, pitches[presetIndex], Articulation.NORMAL, gap)
                assertTrue(dips.all { it < 0.6 }, "$name notes should be separate with gap=$gap, got $dips")
            }
        }
    }

    @Test
    fun testLegatoDoesNotStopTheBow() {
        for (presetIndex in 0..1) {
            val dips = measureDips(presetIndex, 67.0, Articulation.LEGATO)
            assertTrue(dips.all { it > 0.9 }, "Legato should be continuous, got $dips")
        }
    }

    @Test
    fun testRepeatedNotesScheduledInAdvanceAreSeparate() {
        val engine = KSyn.createSynthesizer() as SynthesisEngine
        engine.start()
        val voice = BowedStringVoice()
        val recorder = Recorder()
        engine.add(voice)
        engine.add(recorder)
        voice.getOutputPort().connect(recorder.input)
        recorder.start()

        voice.noteOn(67.0, 0.8, TimeStamp(0.1), Articulation.NORMAL)
        voice.noteOn(67.0, 0.8, TimeStamp(0.6), Articulation.NORMAL)
        advance(engine, 1.0)

        val rate = engine.frameRate.toDouble()
        val steady = rms(recorder.samples, (0.4 * rate).toInt(), (0.58 * rate).toInt())
        val lowest = (0 until (0.1 * rate).toInt() step 100).minOf {
            val start = (0.6 * rate).toInt() + it
            rms(recorder.samples, start, start + (0.02 * rate).toInt())
        }
        assertTrue(steady > 0.01, "First note should sound, got $steady")
        assertTrue(lowest < steady * 0.6, "Scheduled notes should be separate: $lowest vs $steady")
        engine.stop()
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
    fun testPizzicatoAutoDisablesAndLiftsBow() {
        val engine = KSyn.createSynthesizer() as SynthesisEngine
        engine.start()
        val voice = BowedStringVoice()
        val recorder = Recorder()
        engine.add(voice)
        engine.add(recorder)
        voice.getOutputPort().connect(recorder.input)
        recorder.start()

        voice.noteOn(62.0, 0.7, TimeStamp(engine.currentTime), Articulation.NORMAL)
        advance(engine, 0.15)

        val pizzStart = recorder.samples.size
        voice.noteOn(69.0, 0.7, TimeStamp(engine.currentTime), Articulation.PIZZICATO)
        advance(engine, 0.25)

        val pizzRms = rms(recorder.samples, pizzStart + 500, recorder.samples.size)
        var peak = 0.0f
        for (i in pizzStart until recorder.samples.size) {
            peak = maxOf(peak, abs(recorder.samples[i]))
        }
        assertTrue(pizzRms > 0.005, "Pizzicato should ring out after bowed note: $pizzRms")
        assertTrue(peak < 1.5f, "Pizzicato peak should stay within reasonable bounds: $peak")

        voice.decay.set(0.05)
        advance(engine, 0.8)
        assertFalse(voice.isEnabled, "Voice should auto-disable after pizzicato string decay")
        engine.stop()
    }

    @Test
    fun testFourStringsShareSingleModalBodyAndPitchZones() {
        val desc = KSynInstrumentLibrary.voiceDescriptions.find { it.name == "BowedString" }
        assertNotNull(desc, "BowedString should be registered in KSynInstrumentLibrary")
        assertEquals(listOf("Violin", "Viola", "Cello", "DoubleBass"), desc.presetNames.toList())

        val engine = KSyn.createSynthesizer() as SynthesisEngine
        engine.start()
        val polyInst = desc.createPolyphonicInstrument(engine, 4)
        assertTrue(polyInst is BowedStringInstrument, "VoiceDescription should create BowedStringInstrument")
        val violin = polyInst as BowedStringInstrument
        assertEquals(4, violin.stringVoices.size)
        assertSame(violin.modalBody, (violin.sharedProcessor as MutedModalBody).modalBody)

        // Enable 4-string pitch-zone allocation (Violin: G3=55, D4=62, A4=69, E5=76).
        violin.useStringPitchZones = true
        val recorder = Recorder()
        engine.add(violin)
        engine.add(recorder)
        violin.getOutputPort().connect(recorder.input)
        recorder.start()

        // Play two double-stop notes on G string (57 = A3) and D string (64 = E4).
        violin.noteOn(57, 57.0, 0.6, TimeStamp(engine.currentTime), Articulation.TENUTO)
        violin.noteOn(64, 64.0, 0.6, TimeStamp(engine.currentTime), Articulation.TENUTO)
        advance(engine, 0.1)

        assertTrue(violin.stringVoices[0].isEnabled, "G string (index 0) should be active for pitch 57")
        assertTrue(violin.stringVoices[1].isEnabled, "D string (index 1) should be active for pitch 64")
        assertFalse(violin.stringVoices[2].isEnabled, "A string (index 2) should remain disabled")
        assertFalse(violin.stringVoices[3].isEnabled, "E string (index 3) should remain disabled")

        // Play another note on the G string (59 = B3) -> takes over string 0 monophonically.
        violin.noteOn(59, 59.0, 0.6, TimeStamp(engine.currentTime), Articulation.TENUTO)
        advance(engine, 0.05)
        assertFalse(violin.isOn(57), "Old note 57 on G string should be superseded by note 59")
        assertTrue(violin.isOn(59), "New note 59 on G string should be active")
        assertTrue(violin.isOn(64), "Note 64 on D string should still be active")

        engine.stop()
    }

    @Test
    fun testSharedEffectsAndAdditiveModulationOnPolyphonicInstrument() {
        val engine = KSyn.createSynthesizer() as SynthesisEngine
        engine.start()
        val voices = Array<PitchedVoice>(2) { SubtractiveSynthVoice() }
        val reverb = PlateReverb()
        val synthInst = PolyphonicInstrument(engine, voices, sharedProcessor = reverb)
        val vibratoLfo = TriangleOscillator()
        val recorder = Recorder(numParts = 2)

        engine.add(vibratoLfo)
        engine.add(synthInst)
        engine.add(recorder)

        // Connect external TriangleOscillator LFO to instrument pitchOffset (isValueAdded = true).
        vibratoLfo.frequency.set(5.0)
        vibratoLfo.amplitude.set(0.25)
        vibratoLfo.output.connect(synthInst.pitchOffset)

        // PlateReverb has stereo output, so PolyphonicInstrument becomes stereo.
        assertFalse(synthInst.isMono, "PolyphonicInstrument with stereo PlateReverb should have stereo output")
        assertNotNull(synthInst.getPortByName("Time"), "PlateReverb 'Time' port should be exported on instrument")
        assertNotNull(synthInst.getPortByName("Damping"), "PlateReverb 'Damping' port should be exported on instrument")

        synthInst.getOutputPort().connect(0, recorder.input, 0)
        synthInst.getOutputPort().connect(1, recorder.input, 1)
        recorder.start()

        // Set instrument-level Cutoff and PitchBend, plus per-note Cutoff and PitchBend offsets.
        synthInst.setPort("Cutoff", 800.0)
        synthInst.setPitchBend(2.0) // +2 semitones instrument-wide
        synthInst.noteOn(60, 60.0, 0.5, TimeStamp(engine.currentTime))
        synthInst.setPort(60, "Cutoff", 400.0) // +400 Hz per-note additive offset
        synthInst.setPitchBend(60, -1.0) // -1 semitone per-note pitch bend

        advance(engine, 0.25)

        val voice0 = voices[0] as SubtractiveSynthVoice
        // Exported instrument Cutoff is 800, per-note offset on voice0 is +400 -> mixed input is 1200.
        assertEquals(1200.0f, voice0.cutoff.getValues()[0], 1.0f)
        // Base note is 60, per-note pitch bend is -1 -> voice pitch local value is 59.0,
        // plus instrument pitchOffset (+2.0) +/- 0.25 LFO -> total pitch in [60.75, 61.25].
        val mixedPitch = voice0.pitch.getValues()[0]
        assertTrue(
            mixedPitch in 60.7f..61.3f,
            "Mixed pitch should combine note (60) + noteBend (-1) + instBend (+2) + LFO (+/-0.25), got $mixedPitch"
        )
        assertTrue(rms(recorder.samples) > 0.005, "Instrument with shared PlateReverb should output audio")

        engine.stop()
    }

    /** A voice must not disable itself while waiting for a note that was scheduled in advance. */
    @Test
    fun testScheduledArticulationsSpeak() {
        for (articulation in listOf(Articulation.NORMAL, Articulation.PIZZICATO, Articulation.SNAP)) {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            engine.start()
            val voice = BowedStringVoice()
            val recorder = Recorder()
            engine.add(voice)
            engine.add(recorder)
            voice.getOutputPort().connect(recorder.input)
            recorder.start()

            voice.noteOn(62.0, 0.6, TimeStamp(0.5), articulation)
            voice.noteOff(TimeStamp(0.8))
            advance(engine, 0.4)
            assertFalse(voice.isEnabled, "$articulation should not use the CPU before the note starts")
            assertTrue(rms(recorder.samples) < 1.0e-6, "$articulation should be silent before the note starts")

            val waitingFrames = recorder.samples.size
            advance(engine, 0.4)
            val activeRms = rms(recorder.samples, waitingFrames, recorder.samples.size)
            assertTrue(activeRms > 0.005, "$articulation should sound when scheduled in advance, got RMS=$activeRms")

            voice.decay.set(0.05)
            advance(engine, 0.8)
            assertFalse(voice.isEnabled, "$articulation should auto-disable after the note")
            engine.stop()
        }
    }

    @Test
    fun testAllLibraryInstrumentsPlayScheduledNotes() {
        val silent = mutableListOf<String>()
        for (desc in KSynInstrumentLibrary.voiceDescriptions) {
            val engine = KSyn.createSynthesizer() as SynthesisEngine
            engine.start()
            val instrument = desc.createPolyphonicInstrument(engine, 4)
            engine.add(instrument)
            val recorder = Recorder()
            engine.add(recorder)
            instrument.getOutputPort().connect(0, recorder.input, 0)
            recorder.start()

            instrument.noteOn(60, 60.0, 0.6, TimeStamp(0.5))
            advance(engine, 0.85)
            val activeRms = rms(recorder.samples, (0.5 * engine.frameRate).toInt(), recorder.samples.size)
            if (activeRms <= 0.002) silent.add("${desc.name} RMS=$activeRms")
            engine.stop()
        }
        assertTrue(silent.isEmpty(), "Silent when scheduled in advance: $silent")
    }

    @Test
    fun testAllLibraryInstrumentsSpeakInPolyphonicInstrument() {
        for (desc in KSynInstrumentLibrary.voiceDescriptions) {
            for (presetIndex in 0 until desc.presetCount) {
                val engine = KSyn.createSynthesizer() as SynthesisEngine
                // Match KSynInstrumentsScreen setup order: create instrument before engine.start()
                val lineOut = com.softsynth.ksyn.unitgen.LineOut()
                engine.add(lineOut)
                val instrument = desc.createPolyphonicInstrument(engine, 4)
                engine.add(instrument)
                instrument.usePreset(presetIndex)

                val outPort = instrument.getOutputPort()
                val recorder = Recorder(numParts = outPort.numParts)
                engine.add(recorder)
                outPort.connect(0, recorder.input, 0)
                if (outPort.numParts >= 2) {
                    outPort.connect(1, recorder.input, 1)
                }

                lineOut.start()
                recorder.start()
                engine.start()

                instrument.noteOn(60, 60.0, 0.6, TimeStamp(engine.currentTime))
                advance(engine, 0.35)
                val activeRms = rms(recorder.samples)
                assertTrue(
                    activeRms > 0.002,
                    "Instrument ${desc.name} preset ${desc.presetNames[presetIndex]} should produce sound, got RMS=$activeRms"
                )
                instrument.noteOff(60, TimeStamp(engine.currentTime))
                engine.stop()
            }
        }
    }
}
