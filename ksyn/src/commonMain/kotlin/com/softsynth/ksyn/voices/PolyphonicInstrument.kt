/*
 * Copyright 2011 Phil Burk, Mobileer Inc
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

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.unitgen.Circuit
import com.softsynth.ksyn.unitgen.Multiply
import com.softsynth.ksyn.unitgen.PassThrough
import com.softsynth.ksyn.unitgen.UnitGenerator
import com.softsynth.ksyn.unitgen.UnitSink
import com.softsynth.ksyn.unitgen.UnitSource
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.toSample
import com.softsynth.ksyn.unitgen.TwoInDualOut
import com.softsynth.ksyn.util.Instrument

/**
 * The API for this class is likely to change. Please comment on its usefulness.
 *
 * @author Phil Burk (C) 2011 Mobileer Inc
 */
open class PolyphonicInstrument(
    val synth: Synthesizer,
    val voices: Array<PitchedVoice>,
    val sharedProcessor: UnitGenerator? = null,
    protected var voiceAllocator: OnOffAllocator<PitchedVoice> = OnOffAllocator(voices),
) : Circuit(), UnitSource, Instrument {
    private val multiplier0: Multiply
    private val multiplier1: Multiply
    private val pitchPassthrough: PassThrough
    private val ampPassthrough: PassThrough
    private val dualOutput: TwoInDualOut
    private val exportedPortDefaults = LinkedHashMap<String, Float>()
    val amplitude: UnitInputPort
    val pitchOffset: UnitInputPort
    val isMono: Boolean

    init {
        if (sharedProcessor != null) {
            require(sharedProcessor is UnitSink && sharedProcessor is UnitSource) {
                "sharedProcessor must implement both UnitSink and UnitSource."
            }
        }
        multiplier0 = Multiply()
        multiplier1 = Multiply()
        dualOutput = TwoInDualOut()
        pitchPassthrough = PassThrough()
        ampPassthrough = PassThrough()

        val voicesAreMono = (voices[0].getOutputPort().numParts == 1)
        val processorOutPort = (sharedProcessor as? UnitSource)?.getOutputPort()
        isMono = if (processorOutPort != null) {
            processorOutPort.numParts == 1
        } else {
            voicesAreMono
        }

        add(pitchPassthrough)
        if (sharedProcessor != null) {
            add(sharedProcessor)
        }
        add(multiplier0)
        if (!isMono) {
            add(multiplier1)
            add(ampPassthrough)
        }

        pitchOffset = pitchPassthrough.input
        pitchOffset.isValueAdded = true
        addPort(pitchOffset, "PitchOffset")
        pitchOffset.setup(-12.0, 0.0, 12.0)

        if (isMono) {
            amplitude = multiplier0.inputB
        } else {
            amplitude = ampPassthrough.input
            add(dualOutput)
            ampPassthrough.output.connect(multiplier0.inputB)
            ampPassthrough.output.connect(multiplier1.inputB)
            multiplier0.output.connect(dualOutput.inputA)
            multiplier1.output.connect(dualOutput.inputB)
        }
        addPort(amplitude, "Amplitude")
        amplitude.setup(0.0001, 0.4, 2.0)

        val processorInput = (sharedProcessor as? UnitSink)?.input
        // Mix all the voices to either the shared processor or directly to the output multiplier.
        for (voice in voices) {
            val unit = voice.getUnitGenerator()
            val wasEnabled = unit.isEnabled
            // This overrides the enabled property of the voice.
            add(unit)
            if (processorInput != null) {
                voice.getOutputPort().connect(0, processorInput, 0)
                if (!voicesAreMono) {
                    val destPart = if (processorInput.numParts > 1) 1 else 0
                    voice.getOutputPort().connect(1, processorInput, destPart)
                }
            } else {
                voice.getOutputPort().connect(0, multiplier0.inputA, 0)
                if (!isMono) {
                    val srcPart = if (voicesAreMono) 0 else 1
                    voice.getOutputPort().connect(srcPart, multiplier1.inputA, 0)
                }
            }
            val pitchPort = voice.getPitchPort()
            if (pitchPort != null) {
                pitchPassthrough.output.connect(pitchPort)
                pitchPort.isValueAdded = true
            }
            // restore
            unit.isEnabled = wasEnabled
        }

        if (processorOutPort != null) {
            processorOutPort.connect(0, multiplier0.inputA, 0)
            if (!isMono) {
                val srcPart = if (processorOutPort.numParts > 1) 1 else 0
                processorOutPort.connect(srcPart, multiplier1.inputA, 0)
            }
        }

        exportAllInputPorts()
        exportSharedProcessorInputPorts()

        // Ensure synthesisEngine is propagated to all internal units if synth is already an engine.
        (synth as? com.softsynth.ksyn.engine.SynthesisEngine)?.let {
            this.synthesisEngine = it
        }
    }

    /**
     * Connect a PassThrough unit to the input ports of the voices so that they can be controlled
     * together using a single port. Note that this will prevent their individual use. So the
     * "Pitch" and "Amplitude" ports are excluded. Note that this method is a bit funky and is
     * likely to change.
     */
    fun exportAllInputPorts() {
        // Iterate through the ports.
        for (port in voices[0].getUnitGenerator().getPorts()) {
            if (port is UnitInputPort) {
                val voicePortName = port.name
                // FIXME Need better way to identify ports that are per note.
                if (voicePortName != "Pitch" && voicePortName != "Amplitude") {
                    exportNamedInputPort(voicePortName)
                }
            }
        }
    }

    /**
     * Create a UnitInputPort for the circuit that is connected to the named port on each voice
     * through a PassThrough unit. This allows you to control all of the voices at once while still
     * permitting per-voice additive offsets via [setPort] with a tag.
     *
     * @param portName
     * @see exportAllInputPorts
     */
    fun exportNamedInputPort(portName: String) {
        var firstVoicePort: UnitInputPort? = null
        val fanout = PassThrough()
        add(fanout)
        for (voice in voices) {
            val voicePort = voice.getUnitGenerator().getPortByName(portName) as? UnitInputPort
            if (voicePort != null) {
                if (firstVoicePort == null) {
                    firstVoicePort = voicePort
                }
                fanout.output.connect(voicePort)
                voicePort.isValueAdded = true
            }
        }
        if (firstVoicePort != null) {
            fanout.input.isValueAdded = true
            addPort(fanout.input, portName)
            val currentVal = firstVoicePort.get(0)
            exportedPortDefaults[portName.lowercase()] = currentVal
            fanout.input.setup(firstVoicePort.minimum, currentVal, firstVoicePort.maximum)
            // Zero the per-voice local value so the exported fanout port holds the base value
            // and per-note setPort(tag, ...) acts as an additive offset.
            for (voice in voices) {
                val voicePort = voice.getUnitGenerator().getPortByName(portName) as? UnitInputPort
                voicePort?.set(0.0)
            }
        }
    }

    /**
     * Export all control UnitInputPorts of [sharedProcessor] (excluding its audio input) onto this
     * instrument circuit so they appear in UIs and respond to [setPort].
     */
    fun exportSharedProcessorInputPorts() {
        val processor = sharedProcessor ?: return
        val sinkInput = (processor as? UnitSink)?.input
        for (port in processor.getPorts()) {
            if (port is UnitInputPort && port !== sinkInput && !port.name.equals(UnitGenerator.PORT_NAME_INPUT, ignoreCase = true)) {
                port.isValueAdded = true
                if (getPortByName(port.name) == null) {
                    addPort(port, port.name)
                }
            }
        }
    }

    override fun getOutputPort(): UnitOutputPort {
        return if (isMono) multiplier0.output else dualOutput.output
    }

    override fun usePreset(presetIndex: Int) {
        // Restore initial default values on exported voice ports before applying preset,
        // in case a voice's usePreset() only sets a subset of ports (or is a no-op).
        for (voice in voices) {
            for ((lowerName, defaultVal) in exportedPortDefaults) {
                val voicePort = voice.getUnitGenerator().getPortByName(lowerName) as? UnitInputPort
                voicePort?.set(defaultVal)
            }
            voice.usePreset(presetIndex)
        }
        // Then copy values from first voice to instrument fanout ports and zero per-voice offsets.
        for (port in voices[0].getUnitGenerator().getPorts()) {
            if (port is UnitInputPort) {
                val fanPort = getPortByName(port.name) as? UnitInputPort
                if (fanPort != null && fanPort !== amplitude && fanPort !== port) {
                    fanPort.set(port.get(0))
                    for (voice in voices) {
                        val voicePort = voice.getUnitGenerator().getPortByName(port.name) as? UnitInputPort
                        voicePort?.set(0.0)
                    }
                }
            }
        }
    }

    override fun usePreset(
        presetIndex: Int,
        timeStamp: TimeStamp?
    ) {
        usePreset(presetIndex)
    }

    override fun noteOn(tag: Int, pitch: Double, amplitude: Double, timeStamp: TimeStamp?) {
        triggerNoteOn(tag, pitch, amplitude, timeStamp, null)
    }

    override fun noteOn(
        tag: Int,
        pitch: Double,
        amplitude: Double,
        timeStamp: TimeStamp?,
        articulation: Articulation,
    ) {
        triggerNoteOn(tag, pitch, amplitude, timeStamp, articulation)
    }

    private fun triggerNoteOn(
        tag: Int,
        pitch: Double,
        amplitude: Double,
        timeStamp: TimeStamp?,
        articulation: Articulation?,
    ) {
        synth.queueCommand {
            val voice = voiceAllocator.on(tag, pitch)
            val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
            if (articulation != null) {
                voice.noteOn(pitch, amplitude, ts, articulation)
            } else {
                voice.noteOn(pitch, amplitude, ts)
            }
        }
    }

    override fun noteOff(tag: Int, timeStamp: TimeStamp?) {
        synth.queueCommand {
            val voice: PitchedVoice? = voiceAllocator.off(tag)
            val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
            voice?.noteOff(ts)
        }
    }

    override fun setPort(portName: String, value: Double, timeStamp: TimeStamp?) {
        val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
        setPort(portName, value.toSample(), ts)
    }

    override fun setPort(tag: Int, portName: String, value: Double, timeStamp: TimeStamp?) {
        synth.queueCommand {
            val voice = voiceAllocator.findVoice(tag)
            if (voice != null) {
                val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
                voice.setPort(portName, value.toSample(), ts)
            }
        }
    }

    override fun setPitchBend(value: Double, timeStamp: TimeStamp?) {
        val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
        pitchOffset.set(value, ts)
    }

    override fun setPitchBend(tag: Int, value: Double, timeStamp: TimeStamp?) {
        synth.queueCommand {
            val voice = voiceAllocator.findVoice(tag)
            if (voice != null) {
                val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
                voice.setPitchBend(value, ts)
            }
        }
    }

    override fun allNotesOff(timeStamp: TimeStamp?) {
        val ts: TimeStamp = timeStamp ?: TimeStamp(synth.currentTime)
        synth.queueCommand {
            voiceAllocator.allOff()
            for (voice in voices) {
                voice.noteOff(ts)
            }
        }
    }

    // synchronized not strictly needed here since VoiceAllocator isn't explicitly synchronized,
    // but in a concurrent layout we'd leave it atomic checking state
    open fun isOn(tag: Int): Boolean {
        return voiceAllocator.isOn(tag)
    }
}
