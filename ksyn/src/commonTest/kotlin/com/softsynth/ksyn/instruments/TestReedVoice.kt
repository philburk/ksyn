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
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TestReedVoice {

    private class Recorder : UnitGenerator() {
        val input = UnitInputPort("Input")
        val samples = ArrayList<Float>()

        init {
            addPort(input)
        }

        override fun generate() {
            for (value in input.getValues()) {
                assertTrue(value.isFinite(), "Sample must stay finite")
                samples.add(value)
            }
        }
    }

    /** Plays a [ReedInstrument] and records the output. */
    private class Player(presetIndex: Int = 0, seed: Int = 12345) {
        val engine = (KSyn.createSynthesizer() as SynthesisEngine).apply { start() }
        val instrument = ReedInstrument(engine)
        private val recorder = Recorder()

        init {
            engine.add(instrument)
            engine.add(recorder)
            instrument.usePreset(presetIndex)
            instrument.reedVoice.setNoiseSeed(seed)
            instrument.amplitude.set(1.0)
            instrument.getOutputPort().connect(recorder.input)
            recorder.start()
        }

        val now: TimeStamp
            get() = TimeStamp(engine.currentTime)

        fun on(note: Int, articulation: Articulation = Articulation.NORMAL, amplitude: Double = 0.6) {
            instrument.noteOn(note, note.toDouble(), amplitude, now, articulation)
        }

        fun off(note: Int) {
            instrument.noteOff(note, now)
        }

        fun advance(seconds: Double) = runBlocking {
            val targetFrame = engine.frameCount + (seconds * engine.frameRate).toLong()
            while (engine.frameCount < targetFrame) {
                engine.generateNextBuffer()
            }
        }

        fun section(start: Double, end: Double): List<Float> {
            val rate = engine.frameRate
            return recorder.samples.subList((start * rate).toInt(), (end * rate).toInt())
        }

        fun rms(start: Double, end: Double): Double {
            val samples = section(start, end)
            return sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        }

        /** Quietest 10 msec between these times. */
        fun quietest(start: Double, end: Double): Double {
            var result = Double.MAX_VALUE
            var time = start
            while (time + 0.01 <= end) {
                result = minOf(result, rms(time, time + 0.01))
                time += 0.005
            }
            return result
        }

        /** Largest third difference, which is small for a dark tone but large if there is a click. */
        fun roughness(start: Double, end: Double): Double {
            val samples = section(start, end)
            return (3 until samples.size).maxOf { i ->
                abs(samples[i] - (3.0 * samples[i - 1]) + (3.0 * samples[i - 2]) - samples[i - 3])
            }
        }

        /**
         * Measure the pitch in semitones using autocorrelation.
         * This will be an octave high if the pipe is in the wrong register.
         */
        fun pitch(start: Double, end: Double): Double {
            val samples = section(start, end)
            val maxLag = minOf(samples.size / 2, 1000)
            val window = samples.size - maxLag - 1
            fun correlation(lag: Int): Double {
                var product = 0.0
                var energy1 = 0.0
                var energy2 = 0.0
                for (i in 0 until window) {
                    val a = samples[i].toDouble()
                    val b = samples[i + lag].toDouble()
                    product += a * b
                    energy1 += a * a
                    energy2 += b * b
                }
                return product / sqrt((energy1 * energy2) + 1.0e-20)
            }
            val correlations = DoubleArray(maxLag) { if (it < MIN_LAG) -1.0 else correlation(it) }
            val best = correlations.max()
            // Skip the peak around zero, then find the first peak that is nearly as good as the best.
            var lag = MIN_LAG
            while (lag < maxLag - 2 && correlations[lag] > 0.5) lag++
            while (lag < maxLag - 2 &&
                !(correlations[lag] > best - 0.05 && correlations[lag] >= correlations[lag + 1])
            ) lag++
            val before = correlations[lag - 1]
            val peak = correlations[lag]
            val after = correlations[lag + 1]
            val curve = before - (2.0 * peak) + after
            val offset = if (abs(curve) < 1.0e-12) 0.0 else 0.5 * (before - after) / curve
            return 69.0 + (12.0 * log2(engine.frameRate / ((lag + offset) * 440.0)))
        }

        private companion object {
            const val MIN_LAG = 15
        }
    }

    private fun presetIndex(name: String): Int = ReedVoice.presetNames.indexOf(name)

    private fun assertPitch(expected: Double, actual: Double, message: String, tolerance: Double = 0.2) {
        assertTrue(abs(actual - expected) < tolerance, "$message: expected $expected, got $actual")
    }

    @Test
    fun testPresetsPlayInTuneAcrossTheirRange() {
        val ranges = mapOf(
            "Clarinet" to (50..94),
            "BassClarinet" to (34..77),
            "Oboe" to (58..91),
            "EnglishHorn" to (52..81),
            "Bassoon" to (34..75),
            "AltoSax" to (49..80),
            "TenorSax" to (44..75),
            "BaritoneSax" to (36..68),
        )
        assertEquals(ranges.keys.toList(), ReedVoice.presetNames.toList())
        val problems = mutableListOf<String>()
        for ((name, range) in ranges) {
            for (note in range step 5) {
                for (amplitude in listOf(0.1, 0.6, 1.0)) {
                    val player = Player(presetIndex(name))
                    player.instrument.setPort("VibratoDepth", 0.0)
                    player.on(note, amplitude = amplitude)
                    player.advance(0.7)
                    val pitch = player.pitch(0.5, 0.65)
                    val level = player.rms(0.5, 0.65)
                    if (abs(pitch - note) > 0.2 || level !in 0.02..0.7) {
                        problems.add("$name note=$note amplitude=$amplitude: pitch=$pitch, rms=$level")
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test
    fun testEveryArticulationSpeaksOnEveryPreset() {
        val lowNotes = listOf(50, 34, 58, 52, 34, 49, 44, 36)
        val problems = mutableListOf<String>()
        for ((index, name) in ReedVoice.presetNames.withIndex()) {
            for (articulation in Articulation.entries) {
                for (note in listOf(lowNotes[index], lowNotes[index] + 14)) {
                    val player = Player(index)
                    player.on(note, articulation)
                    player.advance(0.5)
                    player.off(note)
                    player.advance(3.0)
                    val level = player.rms(0.0, 0.5)
                    if (level < 0.01) problems.add("$name $articulation $note is too quiet: $level")
                    val peak = player.section(0.0, 3.0).maxOf { abs(it) }
                    if (peak > 1.5f) problems.add("$name $articulation $note is too loud: $peak")
                    if (player.instrument.reedVoice.isEnabled) {
                        problems.add("$name $articulation $note should be disabled when finished")
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test
    fun testArticulationShapes() {
        fun play(articulation: Articulation) = Player(presetIndex("Oboe")).apply {
            on(69, articulation)
            advance(1.2)
        }

        val normal = play(Articulation.NORMAL)
        val normalLevel = normal.rms(0.3, 0.6)

        // Short notes end while the key is still held.
        val staccato = play(Articulation.STACCATO)
        val staccatissimo = play(Articulation.STACCATISSIMO)
        val slap = play(Articulation.SNAP)
        for (short in listOf(staccato, staccatissimo, slap)) {
            assertTrue(short.rms(0.0, 0.1) > normalLevel * 0.3, "Short note should speak, ${short.rms(0.0, 0.1)}")
            assertTrue(short.rms(0.4, 0.6) < normalLevel * 0.01, "Short note should end, ${short.rms(0.4, 0.6)}")
        }
        assertTrue(
            staccatissimo.rms(0.09, 0.15) < staccato.rms(0.09, 0.15) * 0.7,
            "Staccatissimo should be shorter than staccato"
        )

        val marcato = play(Articulation.MARCATO)
        assertTrue(marcato.rms(0.05, 0.15) > marcato.rms(0.5, 1.0) * 1.3, "Marcato should start with an accent")

        val sonFile = play(Articulation.SON_FILE)
        assertTrue(sonFile.rms(0.7, 1.0) > sonFile.rms(0.05, 0.2) * 2.0, "Son file should swell")

        val mute = play(Articulation.MUTE)
        assertTrue(mute.rms(0.3, 0.6) < normalLevel * 0.7, "Mute should be softer")

        // Compare the quietest and loudest parts of the 25 Hz flutter.
        val flutter = play(Articulation.TREMOLO)
        val flutterDepth = flutter.quietest(0.3, 0.6) / flutter.rms(0.3, 0.6)
        val normalDepth = normal.quietest(0.3, 0.6) / normal.rms(0.3, 0.6)
        assertTrue(flutterDepth < normalDepth * 0.8, "Flutter tongue should pulse, $flutterDepth vs $normalDepth")
    }

    @Test
    fun testVibratoStartsAfterTheNote() {
        val player = Player(presetIndex("AltoSax"))
        player.instrument.setPort("VibratoDepth", 0.5)
        player.on(69)
        player.advance(1.6)
        fun wobble(start: Double): Double {
            val pitches = (0 until 10).map { player.pitch(start + (it * 0.025), start + (it * 0.025) + 0.03) }
            return pitches.max() - pitches.min()
        }
        val early = wobble(0.12)
        val late = wobble(1.2)
        assertTrue(late in 0.6..1.3, "Vibrato should be about half a semitone each way, got $late")
        assertTrue(early < late * 0.6, "Vibrato should fade in, $early vs $late")
    }

    @Test
    fun testLegatoSlursAndNormalIsTongued() {
        for (name in listOf("Clarinet", "Oboe", "TenorSax")) {
            for (interval in listOf(-12, -7, 2, 7, 12)) {
                val from = 67
                val to = from + interval

                val legato = Player(presetIndex(name))
                legato.instrument.setPort("VibratoDepth", 0.0)
                legato.on(from, Articulation.LEGATO)
                legato.advance(0.5)
                legato.on(to, Articulation.LEGATO)
                legato.advance(0.02)
                legato.off(from) // released after the new note, as a player would
                legato.advance(0.68)
                val label = "$name slur $from to $to"
                val steady = legato.rms(0.35, 0.45)
                val gap = legato.quietest(0.48, 0.65)
                assertTrue(gap > steady * 0.35, "$label should not have a gap, $gap vs $steady")
                assertPitch(to.toDouble(), legato.pitch(0.9, 1.1), label)

                val tongued = Player(presetIndex(name))
                tongued.instrument.setPort("VibratoDepth", 0.0)
                tongued.on(from)
                tongued.advance(0.5)
                tongued.on(to)
                tongued.advance(0.7)
                val tonguedGap = tongued.quietest(0.48, 0.65)
                assertTrue(tonguedGap < gap * 0.7, "$name $from to $to should be tongued, $tonguedGap vs $gap")
                assertPitch(to.toDouble(), tongued.pitch(0.9, 1.1), "$name tongued $from to $to")
            }
        }
    }

    /**
     * The remains of the previous note, or a sudden breath, can make an oboe jump up an octave.
     * That happens at random, so play many notes, which overlap or have a short gap between them.
     */
    @Test
    fun testTonguedNotesStayInRegister() {
        var count = 0
        val jumps = mutableListOf<String>()
        for (hasGap in listOf(false, true)) {
            for (from in 62..86 step 3) {
                for (interval in listOf(-12, -7, -2, 0, 2, 5, 7, 12)) {
                    val to = from + interval
                    if (to !in 58..91) continue
                    val player = Player(presetIndex("Oboe"), seed = 1000 + count++)
                    player.instrument.setPort("VibratoDepth", 0.0)
                    player.on(from)
                    player.advance(0.27)
                    if (hasGap) player.off(from)
                    player.advance(0.03)
                    player.on(to)
                    player.advance(0.4)
                    val pitch = player.pitch(0.6, 0.66)
                    if (abs(pitch - to) > 1.0) jumps.add("$from to $to hasGap=$hasGap pitch=$pitch")
                }
            }
        }
        assertTrue(count > 100, "Should play many notes, $count")
        assertTrue(jumps.size <= 1, "${jumps.size} of $count notes jumped:\n" + jumps.joinToString("\n"))
    }

    @Test
    fun testScoopFallAndDoit() {
        val scoop = Player(presetIndex("AltoSax"))
        scoop.instrument.setPort("VibratoDepth", 0.0)
        scoop.on(69, Articulation.SCOOP)
        scoop.advance(0.6)
        assertTrue(scoop.pitch(0.03, 0.06) < 68.0, "Scoop should start low, got ${scoop.pitch(0.03, 0.06)}")
        assertPitch(69.0, scoop.pitch(0.3, 0.5), "Scoop should reach the pitch")

        for ((articulation, direction) in listOf(Articulation.FALL to -1.0, Articulation.DOIT to 1.0)) {
            val player = Player(presetIndex("AltoSax"))
            player.instrument.setPort("VibratoDepth", 0.0)
            player.on(69, articulation)
            player.advance(0.5)
            assertPitch(69.0, player.pitch(0.3, 0.5), "$articulation should be steady while held")
            player.off(69)
            player.advance(0.2)
            val slide = (player.pitch(0.64, 0.68) - 69.0) * direction
            assertTrue(slide > 1.5, "$articulation should slide away, got $slide")

            // Interrupt the slide with another note, which must not be stopped or bent by it.
            player.on(64)
            player.advance(0.8)
            assertPitch(64.0, player.pitch(1.1, 1.4), "Note after $articulation should be in tune")
            assertTrue(player.rms(1.1, 1.4) > 0.05, "Note after $articulation should sustain")
        }
    }

    @Test
    fun testLateReleaseOfOldNoteDoesNotStopNewNote() {
        val player = Player()
        player.on(60)
        player.advance(0.3)
        player.on(64)
        player.advance(0.1)
        player.off(60)
        player.advance(0.5)
        assertPitch(64.0, player.pitch(0.6, 0.85), "New note should continue")
        assertTrue(player.rms(0.6, 0.85) > 0.05, "New note should sustain")

        player.off(64)
        player.advance(0.4)
        assertTrue(player.rms(1.15, 1.25) < 0.001, "New note should stop when released")
        player.advance(0.5)
        assertFalse(player.instrument.reedVoice.isEnabled, "Voice should be disabled when finished")
    }

    /** The previous note is still ringing when the next one starts, so changing the pitch too soon makes a click. */
    @Test
    fun testCloseNotesDoNotClick() {
        val problems = mutableListOf<String>()
        for ((from, to) in listOf(60 to 62, 62 to 60, 67 to 72, 72 to 64)) {
            for (gap in listOf(0.0, 0.005, 0.01, 0.02, 0.03)) {
                val player = Player(presetIndex("Clarinet"))
                player.instrument.setPort("BreathNoise", 0.0)
                player.on(from)
                player.advance(0.5)
                player.off(from)
                player.advance(gap)
                val start = player.now.time
                player.on(to)
                player.advance(0.5)
                val steady = maxOf(player.roughness(0.3, 0.45), player.roughness(start + 0.3, start + 0.45))
                val change = player.roughness(start - 0.001, start + 0.04)
                if (change > steady * 1.5) problems.add("$from to $to, gap=$gap: $change vs $steady")
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test
    fun testReturnsToHeldNoteWithoutGap() {
        val player = Player()
        player.on(60)
        player.advance(0.5)
        player.on(64)
        player.advance(0.5)
        player.off(64)
        player.advance(0.5)
        assertPitch(64.0, player.pitch(0.7, 0.95), "Second note")
        assertPitch(60.0, player.pitch(1.2, 1.45), "Should return to the held note")
        val steady = player.rms(1.2, 1.45)
        assertTrue(steady > 0.05, "Held note should sound, got $steady")
        val quietest = player.quietest(0.95, 1.2)
        assertTrue(quietest > steady * 0.3, "Should slur without a gap, got $quietest and $steady")

        player.off(60)
        player.advance(0.4)
        assertTrue(player.rms(1.8, 1.9) < 0.001, "Should stop when both are released")
        player.advance(0.5)
        assertFalse(player.instrument.reedVoice.isEnabled, "Voice should be disabled when finished")
    }

    @Test
    fun testTrill() {
        val player = Player()
        player.on(67)
        player.advance(0.5)
        repeat(8) {
            player.on(69)
            player.advance(0.08)
            player.off(69)
            player.advance(0.08)
        }
        // Each new note is tongued, which stops the breath for a moment. But the returns are slurred.
        repeat(8) { index ->
            val released = 0.58 + (index * 0.16)
            val quietest = player.quietest(released, released + 0.075)
            assertTrue(quietest > 0.03, "Return $index should not have a gap, got $quietest")
        }
        player.advance(0.5)
        assertPitch(67.0, player.pitch(2.0, 2.25), "Should end on the held note")
    }

    @Test
    fun testNotesScheduledInTheFuture() {
        val player = Player()
        // Play a short phrase with a gap, all requested in advance.
        player.instrument.noteOn(60, 60.0, 0.6, TimeStamp(0.5), Articulation.NORMAL)
        player.instrument.noteOff(60, TimeStamp(0.8))
        player.instrument.noteOn(67, 67.0, 0.6, TimeStamp(1.5), Articulation.SCOOP)
        player.instrument.noteOff(67, TimeStamp(2.0))
        player.advance(2.6)
        assertTrue(player.rms(0.0, 0.49) < 1.0e-9, "Should be silent before the first note")
        assertPitch(60.0, player.pitch(0.6, 0.79), "First note")
        assertTrue(player.rms(0.6, 0.79) > 0.05, "First note should sound")
        assertTrue(player.rms(1.2, 1.45) < 0.001, "Should be silent between the notes")
        assertPitch(67.0, player.pitch(1.8, 1.98), "Second note")
        assertTrue(player.rms(2.3, 2.5) < 0.001, "Should be silent at the end")
    }

    @Test
    fun testLibraryCreatesOneVoice() {
        val description = KSynInstrumentLibrary.voiceDescriptions.find { it.name == "Reed" }
        assertNotNull(description, "Reed should be in the library")
        val instrument = description.createPolyphonicInstrument(KSyn.createSynthesizer(), 4)
        assertTrue(instrument is ReedInstrument)
        assertEquals(1, instrument.voices.size)
        for (name in listOf(
            "Brightness", "BreathNoise", "Conicity", "ReedStiffness", "VibratoDepth", "VibratoRate", "BodySize", "BodyMix"
        )) {
            assertNotNull(instrument.getPortByName(name), "$name should be exported")
        }
    }
}
