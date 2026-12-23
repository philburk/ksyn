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

package com.softsynth.ksyn.voices

import com.softsynth.ksyn.KSyn
import com.softsynth.ksyn.engine.SynthesisEngine
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.Circuit
import com.softsynth.ksyn.unitgen.PassThrough
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestMonophonicInstrument {

    /** Writes down what it is asked to play. */
    private class LoggingVoice : Circuit(), PitchedVoice {
        val log = ArrayList<String>()
        private val passThrough = PassThrough()

        val pressure = UnitInputPort("Pressure")

        init {
            add(passThrough)
            addPort(pressure)
        }

        fun takeLog(): List<String> = log.toList().also { log.clear() }

        override fun getOutputPort(): UnitOutputPort = passThrough.output
        override fun getPitchPort(): UnitInputPort? = null
        override fun usePreset(presetIndex: Int) {}

        override fun noteOn(pitch: Double, amplitude: Double, timeStamp: TimeStamp) {
            log.add("on ${pitch.toInt()}")
        }

        override fun noteOn(pitch: Double, amplitude: Double, timeStamp: TimeStamp, articulation: Articulation) {
            log.add("on ${pitch.toInt()} $articulation")
        }

        override fun noteOff(timeStamp: TimeStamp) {
            log.add("off")
        }

        override fun setPitchBend(pitchBend: Double, timeStamp: TimeStamp) {
            log.add("bend ${pitchBend.toInt()}")
        }
    }

    private val engine = (KSyn.createSynthesizer() as SynthesisEngine).apply { start() }
    private val voice = LoggingVoice()
    private val mono = MonophonicInstrument(engine, voice)

    /**
     * Generate one buffer without waiting. We cannot use runBlocking() because it is not available on the web.
     * Nothing else is using the engine so it will not suspend.
     */
    private fun generateBuffer() {
        var result: Result<Unit>? = null
        val generate: suspend () -> Unit = { engine.generateNextBuffer() }
        generate.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        checkNotNull(result) { "generateNextBuffer() should not suspend" }.getOrThrow()
    }

    private fun runUntil(time: Double) {
        while (engine.currentTime <= time) {
            generateBuffer()
        }
    }

    /** Run the commands that are due now and return what the voice was asked to do. */
    private fun played(): List<String> {
        generateBuffer()
        return voice.takeLog()
    }

    @Test
    fun testReturnsToHeldNote() {
        mono.noteOn(60, 60.0, 0.5)
        assertEquals(listOf("on 60 NORMAL"), played())
        mono.noteOn(62, 62.0, 0.5)
        assertEquals(listOf("on 62 NORMAL"), played())
        assertTrue(mono.isOn(60), "Should remember the first note")
        mono.noteOff(62)
        assertEquals(listOf("on 60 LEGATO"), played())
        mono.noteOff(60)
        assertEquals(listOf("off"), played())
        assertFalse(mono.isOn(60))
    }

    @Test
    fun testChordReleasedAtOnceJustStops() {
        for (tag in listOf(60, 64, 67)) mono.noteOn(tag, tag.toDouble(), 0.5)
        played()
        val now = engine.createTimeStamp()
        for (tag in listOf(67, 64, 60)) mono.noteOff(tag, now)
        assertEquals(listOf("off"), played())
    }

    @Test
    fun testNextNoteAtTimeOfRelease() {
        mono.noteOn(60, 60.0, 0.5)
        played()
        // Nothing else is held so this is not a slur, whatever the order.
        val now = engine.createTimeStamp()
        mono.noteOff(60, now)
        mono.noteOn(62, 62.0, 0.5, now, Articulation.LEGATO)
        assertEquals(listOf("off", "on 62 LEGATO"), played())
    }

    @Test
    fun testOverlapsScheduledInTheFuture() {
        // All of these are requested before any of them are played.
        mono.noteOn(60, 60.0, 0.5, TimeStamp(0.1))
        mono.noteOn(62, 62.0, 0.5, TimeStamp(0.2))
        mono.noteOff(62, TimeStamp(0.3))
        mono.noteOff(60, TimeStamp(0.4))
        runUntil(0.05)
        assertEquals(emptyList(), voice.takeLog())
        runUntil(0.15)
        assertEquals(listOf("on 60 NORMAL"), voice.takeLog())
        runUntil(0.25)
        assertEquals(listOf("on 62 NORMAL"), voice.takeLog())
        runUntil(0.35)
        assertEquals(listOf("on 60 LEGATO"), voice.takeLog())
        runUntil(0.45)
        assertEquals(listOf("off"), voice.takeLog())
    }

    @Test
    fun testControlsOnlyAffectTheSoundingNote() {
        mono.noteOn(60, 60.0, 0.5)
        mono.noteOn(62, 62.0, 0.5)
        played()
        mono.setPort(60, "Pressure", 3.0)
        mono.setPitchBend(60, 1.0)
        assertEquals(emptyList(), played())
        assertEquals(0.0f, voice.pressure.get(0))
        mono.setPort(62, "Pressure", 4.0)
        mono.setPitchBend(62, 2.0)
        assertEquals(listOf("bend 2"), played())
        assertEquals(4.0f, voice.pressure.get(0))
        mono.noteOff(62)
        played()
        mono.setPitchBend(60, 1.0)
        assertEquals(listOf("bend 1"), played())
    }

    @Test
    fun testAllNotesOffForgetsHeldNotes() {
        mono.noteOn(60, 60.0, 0.5)
        mono.noteOn(62, 62.0, 0.5)
        played()
        mono.allNotesOff()
        assertEquals(listOf("off"), played())
        mono.noteOff(62)
        assertEquals(emptyList(), played())
    }

    @Test
    fun testPolyphonicInstrumentWithOneVoiceDoesNotReturn() {
        val otherVoice = LoggingVoice()
        val poly = PolyphonicInstrument(engine, arrayOf<PitchedVoice>(otherVoice))
        poly.noteOn(60, 60.0, 0.5)
        poly.noteOn(62, 62.0, 0.5)
        poly.noteOff(62)
        generateBuffer()
        assertEquals(listOf("on 60", "on 62", "off"), otherVoice.takeLog())
    }
}
