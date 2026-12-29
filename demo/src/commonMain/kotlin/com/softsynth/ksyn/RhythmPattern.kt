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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.softsynth.ksyn.instruments.DrumVoice
import com.softsynth.ksyn.instruments.DrumWoodFM
import com.softsynth.ksyn.instruments.NoiseHit
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.ksyn.voices.VoiceDescription

/**
 * A drum that can be chosen for a row of the pattern. Unlike a melodic instrument, it is always played at one pitch.
 */
class RhythmInstrument(
    val name: String,
    val description: VoiceDescription,
    presetName: String,
    val pitch: Double = 60.0,
) {
    val presetIndex: Int = description.presetNames.indexOf(presetName)

    init {
        require(presetIndex >= 0) { "There is no preset called $presetName" }
    }

    companion object {
        private val drum = DrumVoice.getVoiceDescription()
        private val noise = NoiseHit.getVoiceDescription()
        private val wood = DrumWoodFM.getVoiceDescription()

        /** The first ones are the default rows of the pattern. */
        val ALL = listOf(
            RhythmInstrument("Kick", drum, "Kick", 32.0),
            RhythmInstrument("Low Tom", drum, "LowTom", 41.0),
            RhythmInstrument("Mid Tom", drum, "MidTom", 47.0),
            RhythmInstrument("High Tom", drum, "HighTom", 52.0),
            RhythmInstrument("Low Conga", drum, "Conga", 58.0),
            RhythmInstrument("High Conga", drum, "Conga", 62.0),
            RhythmInstrument("Low Timbale", drum, "LowTimbale", 47.0),
            RhythmInstrument("High Timbale", drum, "HighTimbale", 54.0),
            RhythmInstrument("Wood Block", wood, "WoodBlockFM"),
            RhythmInstrument("Clave", wood, "ClaveFM"),
            RhythmInstrument("Short Noise", noise, "ShortNoiseHit"),
            RhythmInstrument("Long Noise", noise, "LongNoiseHit"),
            RhythmInstrument("Slow Noise", noise, "SlowNoiseHit"),
        )
    }
}

/** One row of the pattern. It has its own instrument, so it never cuts off another row. */
class RhythmRow(
    private val synth: Synthesizer,
    private val output: UnitInputPort,
    instrumentIndex: Int,
    pattern: String,
) {
    /** Index in [RhythmInstrument.ALL]. */
    var instrumentIndex by mutableIntStateOf(instrumentIndex)
        private set

    val rhythmInstrument: RhythmInstrument
        get() = RhythmInstrument.ALL[instrumentIndex]

    /** Number of times that the synthesizer has finished changing the preset. */
    var appliedPresetCount by mutableIntStateOf(0)
        private set

    var instrument by mutableStateOf(createInstrument())
        private set

    /** True for each step that is played. */
    val steps = mutableStateListOf<Boolean>().apply { for (c in pattern) add(c == 'x') }

    private fun createInstrument(): PolyphonicInstrument {
        val choice = rhythmInstrument
        val created = choice.description.createPolyphonicInstrument(synth, 1)
        synth.add(created)
        // The ports do not change until the synthesizer runs this.
        synth.queueCommand {
            created.usePreset(choice.presetIndex)
            appliedPresetCount++
        }
        // Play in the center.
        val source = created.getOutputPort()
        source.connect(0, output, 0)
        source.connect(if (source.numParts > 1) 1 else 0, output, 1)
        return created
    }

    fun useInstrument(index: Int) {
        if (index == instrumentIndex) return
        val previous = instrument
        instrumentIndex = index
        instrument = createInstrument()
        previous.getOutputPort().disconnectAll()
        synth.remove(previous)
    }

    fun play(time: Double) {
        instrument.noteOn(0, rhythmInstrument.pitch, VELOCITY, TimeStamp(time))
    }

    companion object {
        private const val VELOCITY = 0.8
    }
}

/**
 * Drum machine with a grid of [NUM_ROWS] drums by [NUM_STEPS] 16th notes.
 *
 * @param output where the drums are heard, in stereo
 */
class RhythmPattern(synth: Synthesizer, output: UnitInputPort) {
    val rows = List(NUM_ROWS) { RhythmRow(synth, output, it, STARTING_PATTERN[it]) }

    val sequencer = StepSequencer(synth, NUM_STEPS) { step, time ->
        for (row in rows) {
            if (row.steps[step]) row.play(time)
        }
    }

    /** Turn off every step. The drums do not change. */
    fun clear() {
        for (row in rows) for (step in row.steps.indices) row.steps[step] = false
    }

    companion object {
        const val NUM_ROWS = 8
        const val NUM_STEPS = 32

        private val STARTING_PATTERN = listOf(
            "x.......x.x.....x.......x.......",
            "..............................x.",
            "............................xx..",
            "..........................xx....",
            "......xx......xx......xx........",
            "...x........x......x............",
            "................................",
            "....x.......x.......x...........",
        )
    }
}
