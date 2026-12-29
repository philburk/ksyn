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
import com.softsynth.ksyn.data.FloatSample
import com.softsynth.ksyn.data.SegmentedEnvelope
import com.softsynth.ksyn.engine.SynthesisEngine
import com.softsynth.ksyn.instruments.KSynInstrumentLibrary
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A disabled unit keeps its last output block, which is read again for every block.
 * So that block must be constant or it will make a tone at the block rate.
 */
class TestAutoDisableOutput {

    /** A sine wave that is modulated by a unit that can disable the whole circuit. */
    private class ModulatedSine(val source: UnitGenerator, frequency: Double) : Circuit() {
        val osc = SineOscillator()

        init {
            add(source)
            add(osc)
            osc.frequency.set(frequency)
            (source.getPortByName(PORT_NAME_OUTPUT) as UnitOutputPort).connect(osc.amplitude)
            (source as SupportsAutoDisable).setupAutoDisable(this)
        }
    }

    /** Runs a unit by pulling data from it, like a LineOut would. */
    private class Player(val source: UnitGenerator, output: UnitOutputPort) {
        val engine = (KSyn.createSynthesizer() as SynthesisEngine).apply { start() }

        init {
            val sink = PassThrough()
            engine.add(source)
            engine.add(sink)
            output.connect(0, sink.input, 0)
            sink.start()
        }

        fun advance(seconds: Double) = runBlocking {
            val targetFrame = engine.frameCount + (seconds * engine.frameRate).toLong()
            while (engine.frameCount < targetFrame) {
                engine.generateNextBuffer()
            }
        }

        fun advanceUntilDisabled(unit: UnitGenerator, maxSeconds: Double) {
            val endTime = engine.currentTime + maxSeconds
            while (unit.isEnabled && engine.currentTime < endTime) advance(0.01)
            assertFalse(unit.isEnabled, "should be disabled by now")
        }
    }

    private fun assertSteady(port: UnitOutputPort, message: String) {
        for (part in 0 until port.numParts) {
            val values = port.getValues(part)
            assertTrue(values.all { it == values[0] }, "$message is frozen at ${values.toList()}")
        }
    }

    /** Check every disabled unit inside a circuit. */
    private fun assertDisabledUnitsAreSteady(unit: UnitGenerator, message: String) {
        if (unit is Circuit) {
            unit.getUnits().forEach { assertDisabledUnitsAreSteady(it, message) }
        } else if (!unit.isEnabled) {
            for (port in unit.getPorts()) {
                if (port is UnitOutputPort) assertSteady(port, "$message ${unit::class.simpleName}.${port.name}")
            }
        }
    }

    @Test
    fun testOutputIsSteadyAfterEnvelopeQueue() {
        // Try many lengths because the queue can finish anywhere in a block.
        for (extraFrames in 0..15) {
            for (lastValue in listOf(0.0, 0.08)) {
                val reader = VariableRateMonoReader()
                val circuit = ModulatedSine(reader, 1000.0)
                val player = Player(circuit, circuit.osc.output)
                val duration = (200 + extraFrames) * player.engine.framePeriod
                reader.dataQueue.queue(SegmentedEnvelope(doubleArrayOf(0.005, 0.5, duration, lastValue)))
                player.advance(0.002)
                assertTrue(circuit.isEnabled, "should be playing")
                player.advanceUntilDisabled(circuit, 0.1)
                assertSteady(circuit.osc.output, "$extraFrames extra frames, last value $lastValue")
            }
        }
    }

    @Test
    fun testOutputIsSteadyAfterSample() {
        for (numFrames in 200..215) {
            val reader = FixedRateMonoReader()
            val circuit = ModulatedSine(reader, 1000.0)
            val player = Player(circuit, circuit.osc.output)
            reader.dataQueue.queue(FloatSample(FloatArray(numFrames) { 0.5f }, 1))
            player.advance(0.002)
            player.advanceUntilDisabled(circuit, 0.1)
            assertSteady(circuit.osc.output, "$numFrames frames")
        }
    }

    @Test
    fun testOutputIsSteadyAfterGate() {
        for (envelope in listOf(EnvelopeDAHDSR(), EnvelopeAttackDecay())) {
            val name = envelope::class.simpleName
            // Loud, so that the end of the envelope is easy to see.
            (envelope.getPortByName("Amplitude") as UnitInputPort).set(1000.0)
            val circuit = ModulatedSine(envelope, 1000.0)
            val player = Player(circuit, circuit.osc.output)
            envelope.input.on()
            player.advance(0.1)
            envelope.input.off()
            player.advanceUntilDisabled(circuit, 5.0)
            assertSteady(circuit.osc.output, "$name")
        }
    }

    @Test
    fun testOutputIsSteadyAfterResonatorsBecomeQuiet() {
        for (resonator in listOf(VariableStringResonator(), FilterComb(), BowedString(), ReedPipe())) {
            val name = resonator::class.simpleName
            val circuit = ModulatedSine(resonator, 1000.0)
            val player = Player(circuit, circuit.osc.output)
            (resonator.getPortByName("Decay") as? UnitInputPort)?.set(0.1)
            resonator.input.set(0.5)
            circuit.isEnabled = true
            player.advance(0.01)
            resonator.input.set(0.0)
            player.advanceUntilDisabled(circuit, 5.0)
            assertSteady(circuit.osc.output, "$name")
        }
    }

    @Test
    fun testOutputIsSteadyAfterLibraryInstruments() {
        for (desc in KSynInstrumentLibrary.voiceDescriptions + KSynInstrumentLibrary.rhythmVoiceDescriptions) {
            val engine = (KSyn.createSynthesizer() as SynthesisEngine).apply { start() }
            val instrument = desc.createPolyphonicInstrument(engine, 2)
            val sink = PassThrough()
            engine.add(instrument)
            engine.add(sink)
            instrument.getOutputPort().connect(0, sink.input, 0)
            sink.start()
            instrument.noteOn(60, 60.0, 0.6, TimeStamp(engine.currentTime))
            runBlocking {
                while (engine.currentTime < 0.2) engine.generateNextBuffer()
                instrument.noteOff(60, TimeStamp(engine.currentTime))
                while (engine.currentTime < 5.0) engine.generateNextBuffer()
            }
            assertDisabledUnitsAreSteady(instrument, desc.name)
        }
    }

    @Test
    fun testSustainPointAfterLastFrameHolds() {
        // The note should hold at the end of the envelope until queueOff().
        val envelope = SegmentedEnvelope(doubleArrayOf(0.01, 1.0, 0.01, 0.4))
        envelope.sustainBegin = 2
        envelope.sustainEnd = 2
        val reader = VariableRateMonoReader()
        val circuit = ModulatedSine(reader, 1000.0)
        val player = Player(circuit, circuit.osc.output)

        repeat(2) { note ->
            reader.dataQueue.queueOn(envelope)
            player.advance(0.5)
            assertTrue(circuit.isEnabled, "note $note should still be sustaining")
            assertEquals(0.4, reader.output.value.toDouble(), 1.0e-5, "note $note sustain level")

            reader.dataQueue.queueOff(envelope)
            player.advance(0.1)
            assertFalse(circuit.isEnabled, "note $note should be finished")
            assertSteady(circuit.osc.output, "note $note")
        }
    }

    @Test
    fun testModulationSourceKeepsItsLastValue() {
        // Disabling a control signal must not force it to zero.
        val reader = VariableRateMonoReader()
        reader.setupAutoDisable()
        val player = Player(reader, reader.output)
        reader.dataQueue.queue(SegmentedEnvelope(doubleArrayOf(0.01, 1.0, 0.01, 0.7)))
        player.advance(0.1)
        assertFalse(reader.isEnabled, "should be finished")
        for (value in reader.output.getValues()) {
            assertEquals(0.7, value.toDouble(), 1.0e-5, "should hold the last value")
        }
    }

    @Test
    fun testClearThenQueueAtTheSameTimeStillPlays() {
        val reader = VariableRateMonoReader()
        val circuit = ModulatedSine(reader, 1000.0)
        val player = Player(circuit, circuit.osc.output)
        val envelope = SegmentedEnvelope(doubleArrayOf(0.05, 1.0, 0.05, 0.0))
        reader.dataQueue.queue(envelope)
        player.advance(0.02)
        reader.dataQueue.clear()
        reader.dataQueue.queue(envelope)
        player.advance(0.04)
        assertTrue(circuit.isEnabled, "the new envelope should be playing")
        assertTrue(abs(reader.output.value) > 0.1f, "the new envelope should be heard")
    }
}
