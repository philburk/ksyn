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

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.data.FloatSample
import com.softsynth.ksyn.dsp.OnePoleLowPass
import com.softsynth.ksyn.ports.UnitInputPort
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.unitgen.BowedString
import com.softsynth.ksyn.unitgen.Circuit
import com.softsynth.ksyn.unitgen.EnvelopeDAHDSR
import com.softsynth.ksyn.unitgen.FixedRateMonoReader
import com.softsynth.ksyn.unitgen.Multiply
import com.softsynth.ksyn.unitgen.PassThrough
import com.softsynth.ksyn.unitgen.PitchToFrequency
import com.softsynth.ksyn.util.PseudoRandom
import com.softsynth.ksyn.voices.Articulation
import com.softsynth.ksyn.voices.PitchedVoice
import com.softsynth.ksyn.voices.PolyphonicInstrument
import com.softsynth.ksyn.voices.VoiceDescription
import com.softsynth.math.AudioMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * Physical-modeling bowed string voice using a [BowedString] digital waveguide,
 * with [EnvelopeDAHDSR] envelopes shaping bow velocity and bow pressure according
 * to the requested [Articulation].
 *
 * This voice models a single string without an acoustic body resonator. When assembled
 * into a [BowedStringInstrument] (via [getVoiceDescription] / [BowedStringInstrument]),
 * multiple [BowedStringVoice] instances share a single [com.softsynth.ksyn.unitgen.ModalBody]
 * just like the four strings of a real violin, viola, cello, or double bass.
 */
class BowedStringVoice : Circuit(), PitchedVoice {

    internal data class StringPreset(
        val name: String,
        val bodySize: Double,
        val brightness: Double,
        val decay: Double,
        val bowPosition: Double,
        val resonance: Double,
        val bodyMix: Double,
        val attackScale: Double,
        val openStringPitches: DoubleArray,
    )

    private val p2f = PitchToFrequency()
    private val bowVelocityEnv = EnvelopeDAHDSR()
    private val bowPressureEnv = EnvelopeDAHDSR()
    private val pluckReader = FixedRateMonoReader()
    private val dampReader = FixedRateMonoReader()
    private val brightnessControl = PassThrough()
    private val brightnessMuteScaler = Multiply()
    private val bowedString = BowedString(minFrequency = MIN_FREQUENCY)
    private val outputGain = Multiply()

    // Pre-allocated pizzicato resources to avoid heap allocations on the audio thread.
    private val pluckSoftener = OnePoleLowPass()
    private val pluckRandom = PseudoRandom()
    private val dampSample = FloatSample(MAX_PRE_DAMP_FRAMES + 1)
    private val burstSamples = Array(2) { FloatSample(MAX_PLUCK_BUFFER_FRAMES) }
    private val noiseScratch = FloatArray(MAX_BURST_NOISE_FRAMES)
    private var burstSlot = 0
    private var dampSampleFrameRate = -1.0
    private var dampSampleFrames = 0

    private var notePitch: Double = 60.0
    private var notePitchBend: Double = 0.0

    val pitch: UnitInputPort
    val amplitude: UnitInputPort
    val bowPosition: UnitInputPort
    val decay: UnitInputPort
    val brightness: UnitInputPort

    private var activePreset = PRESETS[0]

    init {
        add(p2f)
        add(bowVelocityEnv)
        add(bowPressureEnv)
        add(pluckReader)
        add(dampReader)
        add(brightnessControl)
        add(brightnessMuteScaler)
        add(bowedString)
        add(outputGain)

        p2f.output.connect(bowedString.frequency)

        bowVelocityEnv.output.connect(bowedString.bowVelocity)
        bowPressureEnv.output.connect(bowedString.bowPressure)
        pluckReader.output.connect(bowedString.input)
        dampReader.output.connect(bowedString.fingerDamping)

        brightnessControl.output.connect(brightnessMuteScaler.inputA)
        brightnessMuteScaler.inputB.set(1.0)
        brightnessMuteScaler.output.connect(bowedString.brightness)

        bowedString.output.connect(outputGain.inputA)

        pitch = p2f.input
        pitch.isValueAdded = true
        addPort(pitch, "Pitch")

        amplitude = outputGain.inputB
        addPort(amplitude, "Amplitude")

        bowPosition = bowedString.bowPosition
        addPort(bowPosition, "BowPosition")

        decay = bowedString.decay
        addPort(decay, "Decay")

        brightness = brightnessControl.input
        brightness.setup(bowedString.brightness)
        addPort(brightness, "Brightness")

        pitch.setup(0.0, 60.0, 128.0)
        amplitude.setup(0.0, 0.8, 2.0)

        bowedString.setupAutoDisable(this)

        usePreset(0)
    }

    override fun noteOn(pitch: Double, amplitude: Double, timeStamp: TimeStamp) {
        noteOn(pitch, amplitude, timeStamp, Articulation.NORMAL)
    }

    override fun noteOn(
        pitch: Double,
        amplitude: Double,
        timeStamp: TimeStamp,
        articulation: Articulation,
    ) {
        isEnabled = true

        notePitch = pitch
        notePitchBend = 0.0
        val clampedAmp = amplitude.coerceIn(0.0, 1.0)
        p2f.input.set(notePitch, timeStamp)
        val muteAmpScale = if (articulation == Articulation.MUTE) MUTE_AMPLITUDE_SCALE else 1.0
        this.amplitude.set((0.35 + (0.65 * clampedAmp)) * muteAmpScale, timeStamp)

        applyMuteOffset(isMuted = articulation == Articulation.MUTE, timeStamp = timeStamp)

        if (articulation == Articulation.PIZZICATO) {
            triggerPizzicato(pitch, clampedAmp, timeStamp)
        } else {
            triggerBowedArticulation(clampedAmp, articulation, timeStamp)
        }
    }

    override fun setPitchBend(pitchBend: Double, timeStamp: TimeStamp) {
        notePitchBend = pitchBend
        p2f.input.set(notePitch + notePitchBend, timeStamp)
    }

    override fun noteOff(timeStamp: TimeStamp) {
        bowVelocityEnv.input.off(timeStamp)
        bowPressureEnv.input.off(timeStamp)
    }

    private fun applyMuteOffset(isMuted: Boolean, timeStamp: TimeStamp) {
        brightnessMuteScaler.inputB.set(if (isMuted) MUTE_BRIGHTNESS_SCALE else 1.0, timeStamp)
    }

    private fun triggerBowedArticulation(
        amplitude: Double,
        articulation: Articulation,
        timeStamp: TimeStamp,
    ) {
        val scale = activePreset.attackScale
        val baseVelAmp = 0.35 + (0.55 * amplitude)
        val basePressAmp = 0.42 + (0.25 * amplitude)

        when (articulation) {
            Articulation.NORMAL -> {
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.025 * scale,
                    hold = 0.0,
                    decay = 0.08,
                    sustain = 0.85,
                    release = 0.06,
                    amp = baseVelAmp,
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.015 * scale,
                    hold = 0.0,
                    decay = 0.08,
                    sustain = 0.85,
                    release = 0.10,
                    amp = basePressAmp,
                    timeStamp = timeStamp,
                )
            }
            Articulation.MUTE -> {
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.05 * scale,
                    hold = 0.0,
                    decay = 0.12,
                    sustain = 0.80,
                    release = 0.10,
                    amp = baseVelAmp * 0.65,
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.03 * scale,
                    hold = 0.0,
                    decay = 0.12,
                    sustain = 0.85,
                    release = 0.12,
                    amp = basePressAmp * 0.75,
                    timeStamp = timeStamp,
                )
            }
            Articulation.STACCATO -> {
                // Bow stops moving while keeping pressure briefly so the bow hair damps the string.
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.012 * scale,
                    hold = 0.045,
                    decay = 0.05,
                    sustain = 0.0,
                    release = 0.02,
                    amp = baseVelAmp,
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.008 * scale,
                    hold = 0.08,
                    decay = 0.12,
                    sustain = 0.35,
                    release = 0.04,
                    amp = basePressAmp,
                    timeStamp = timeStamp,
                )
            }
            Articulation.STACCATISSIMO -> {
                // Short bounced stroke: both velocity and pressure drop to 0 so the string rings briefly.
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.008 * scale,
                    hold = 0.022,
                    decay = 0.045,
                    sustain = 0.0,
                    release = 0.02,
                    amp = baseVelAmp,
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.006 * scale,
                    hold = 0.018,
                    decay = 0.035,
                    sustain = 0.0,
                    release = 0.015,
                    amp = basePressAmp,
                    timeStamp = timeStamp,
                )
            }
            Articulation.TENUTO -> {
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.035 * scale,
                    hold = 0.0,
                    decay = 0.10,
                    sustain = 0.92,
                    release = 0.10,
                    amp = baseVelAmp,
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.020 * scale,
                    hold = 0.0,
                    decay = 0.10,
                    sustain = 0.92,
                    release = 0.14,
                    amp = basePressAmp,
                    timeStamp = timeStamp,
                )
            }
            Articulation.SON_FILE -> {
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.50 * scale,
                    hold = 0.10,
                    decay = 0.35,
                    sustain = 0.95,
                    release = 0.45,
                    amp = baseVelAmp * 0.80,
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.35 * scale,
                    hold = 0.10,
                    decay = 0.30,
                    sustain = 0.90,
                    release = 0.55,
                    amp = basePressAmp * 0.60,
                    timeStamp = timeStamp,
                )
            }
            Articulation.MARCATO -> {
                // Strong initial accent hump that settles to a lower sustained body (< 1.0).
                // Hold long enough (~140ms) for the string to build full Helmholtz energy before decaying.
                configureEnvelope(
                    env = bowVelocityEnv,
                    attack = 0.012 * scale,
                    hold = 0.14,
                    decay = 1.0,
                    sustain = 0.38,
                    release = 0.08,
                    amp = (baseVelAmp * 1.25).coerceAtMost(1.0),
                    timeStamp = timeStamp,
                )
                configureEnvelope(
                    env = bowPressureEnv,
                    attack = 0.008 * scale,
                    hold = 0.14,
                    decay = 1.0,
                    sustain = 0.50,
                    release = 0.10,
                    amp = (basePressAmp * 1.30).coerceAtMost(1.2),
                    timeStamp = timeStamp,
                )
            }
            Articulation.PIZZICATO -> Unit // Handled by triggerPizzicato.
        }

        bowVelocityEnv.input.on(timeStamp)
        bowPressureEnv.input.on(timeStamp)
    }

    private fun configureEnvelope(
        env: EnvelopeDAHDSR,
        attack: Double,
        hold: Double,
        decay: Double,
        sustain: Double,
        release: Double,
        amp: Double,
        timeStamp: TimeStamp,
    ) {
        env.attack.set(attack, timeStamp)
        env.hold.set(hold, timeStamp)
        env.decay.set(decay, timeStamp)
        env.sustain.set(sustain, timeStamp)
        env.release.set(release, timeStamp)
        env.amplitude.set(amp, timeStamp)
    }

    private fun updateDampBuffer(frameRateLocal: Double) {
        if (frameRateLocal == dampSampleFrameRate) return
        dampSampleFrameRate = frameRateLocal
        val preDampFrames = (PRE_DAMP_SECONDS * frameRateLocal).toInt().coerceIn(1, MAX_PRE_DAMP_FRAMES)
        dampSampleFrames = preDampFrames + 1
        val dampBuf = dampSample.buffer
        for (n in 0 until preDampFrames) {
            dampBuf[n] = 0.9f
        }
        dampBuf[preDampFrames] = 0.0f
    }

    private fun triggerPizzicato(pitch: Double, amplitude: Double, timeStamp: TimeStamp) {
        // Lift the bow immediately so the string vibrates freely.
        bowVelocityEnv.release.set(0.005, timeStamp)
        bowPressureEnv.release.set(0.005, timeStamp)
        bowVelocityEnv.amplitude.set(0.0, timeStamp)
        bowPressureEnv.amplitude.set(0.0, timeStamp)
        bowVelocityEnv.input.off(timeStamp)
        bowPressureEnv.input.off(timeStamp)

        val freq = AudioMath.pitchToFrequency(pitch).coerceAtLeast(MIN_FREQUENCY)
        val frameRateLocal = synthesisEngine?.frameRate?.toDouble() ?: 44100.0
        updateDampBuffer(frameRateLocal)
        val preDampFrames = dampSampleFrames - 1

        val period = (frameRateLocal / freq).toInt().coerceAtLeast(1)
        val burstLength = (PLUCK_BURST_SECONDS * frameRateLocal).toInt()
            .coerceIn(1, minOf(period, MAX_BURST_NOISE_FRAMES))
        for (n in 0 until burstLength) {
            val window = 0.5 - (0.5 * cos(2.0 * PI * (n + 1) / (burstLength + 1)))
            noiseScratch[n] = (pluckRandom.nextRandomDouble().toFloat() * 0.5f * window.toFloat())
        }

        val posRaw = bowPosition.getValues()[0].toDouble()
        val pos = if (posRaw > 0.0) posRaw.coerceIn(0.04, 0.5) else activePreset.bowPosition
        val combDelay = (pos * period).toInt().coerceAtLeast(1)
        val rawLength = minOf(
            burstLength + combDelay + (period / 2),
            MAX_PLUCK_BUFFER_FRAMES - preDampFrames,
        ).coerceAtLeast(1)

        val burstSample = burstSamples[burstSlot]
        burstSlot = (burstSlot + 1) % burstSamples.size
        val burstBuf = burstSample.buffer
        for (n in 0 until preDampFrames) {
            burstBuf[n] = 0.0f
        }

        pluckSoftener.clear()
        pluckSoftener.setCutoff(freq * (8.0 + (16.0 * amplitude)), frameRateLocal)
        var peak = 0.0f
        for (n in 0 until rawLength) {
            val direct = if (n < burstLength) noiseScratch[n] else 0.0f
            val delayedIndex = n - combDelay
            val delayed = if (delayedIndex in 0 until burstLength) noiseScratch[delayedIndex] else 0.0f
            val filtered = pluckSoftener.process(direct - delayed)
            burstBuf[preDampFrames + n] = filtered
            peak = maxOf(peak, abs(filtered))
        }
        if (peak > 0.0f) {
            val scale = (PLUCK_PEAK * (0.4f + (0.6f * amplitude.toFloat()))) / peak
            for (n in 0 until rawLength) {
                burstBuf[preDampFrames + n] *= scale
            }
        }

        dampReader.dataQueue.queueImmediate(dampSample, 0, dampSampleFrames, timeStamp)
        pluckReader.dataQueue.queueImmediate(burstSample, 0, preDampFrames + rawLength, timeStamp)
    }

    override fun getOutputPort(): UnitOutputPort = outputGain.output

    override fun getPitchPort(): UnitInputPort = pitch

    override fun usePreset(presetIndex: Int) {
        val preset = PRESETS[presetIndex % PRESETS.size]
        activePreset = preset
        brightness.set(preset.brightness)
        decay.set(preset.decay)
        bowPosition.set(preset.bowPosition)
    }

    companion object {
        private const val MIN_FREQUENCY = 32.0
        private const val PRE_DAMP_SECONDS = 0.006
        private const val PLUCK_BURST_SECONDS = 0.002
        private const val PLUCK_PEAK = 1.1f

        // Sized to support up to 96 kHz down to MIN_FREQUENCY (32 Hz).
        private const val MAX_PRE_DAMP_FRAMES = 600
        private const val MAX_BURST_NOISE_FRAMES = 256
        private const val MAX_PLUCK_BUFFER_FRAMES = MAX_PRE_DAMP_FRAMES + 4096

        internal const val MUTE_AMPLITUDE_SCALE = 0.70
        internal const val MUTE_BRIGHTNESS_SCALE = 0.45
        internal const val MUTE_RESONANCE_SCALE = 0.65
        internal const val MUTE_BODY_MIX_SCALE = 0.70

        /** Open string MIDI pitches for Violin: G3 (55), D4 (62), A4 (69), E5 (76). */
        val VIOLIN_OPEN_STRINGS = doubleArrayOf(55.0, 62.0, 69.0, 76.0)

        /** Open string MIDI pitches for Viola: C3 (48), G3 (55), D4 (62), A4 (69). */
        val VIOLA_OPEN_STRINGS = doubleArrayOf(48.0, 55.0, 62.0, 69.0)

        /** Open string MIDI pitches for Cello: C2 (36), G2 (43), D3 (50), A3 (57). */
        val CELLO_OPEN_STRINGS = doubleArrayOf(36.0, 43.0, 50.0, 57.0)

        /** Open string MIDI pitches for Double Bass: E1 (28), A1 (33), D2 (38), G2 (43). */
        val DOUBLE_BASS_OPEN_STRINGS = doubleArrayOf(28.0, 33.0, 38.0, 43.0)

        internal val PRESETS = listOf(
            StringPreset(
                name = "Violin",
                bodySize = 1.0,
                brightness = 0.60,
                decay = 3.0,
                bowPosition = 0.14,
                resonance = 1.0,
                bodyMix = 0.75,
                attackScale = 1.0,
                openStringPitches = VIOLIN_OPEN_STRINGS,
            ),
            StringPreset(
                name = "Viola",
                bodySize = 1.25,
                brightness = 0.55,
                decay = 3.2,
                bowPosition = 0.14,
                resonance = 1.0,
                bodyMix = 0.75,
                attackScale = 1.15,
                openStringPitches = VIOLA_OPEN_STRINGS,
            ),
            StringPreset(
                name = "Cello",
                bodySize = 2.5,
                brightness = 0.58,
                decay = 4.0,
                bowPosition = 0.13,
                resonance = 1.05,
                bodyMix = 0.75,
                attackScale = 1.40,
                openStringPitches = CELLO_OPEN_STRINGS,
            ),
            StringPreset(
                name = "DoubleBass",
                bodySize = 4.6,
                brightness = 0.55,
                decay = 4.5,
                bowPosition = 0.12,
                resonance = 1.10,
                bodyMix = 0.75,
                attackScale = 1.80,
                openStringPitches = DOUBLE_BASS_OPEN_STRINGS,
            ),
        )

        val presetNames = PRESETS.map { it.name }.toTypedArray()

        fun getVoiceDescription(): VoiceDescription = MyVoiceDescription
    }

    private object MyVoiceDescription : VoiceDescription("BowedString", presetNames) {
        override val voiceClassName: String
            get() = "com.softsynth.ksyn.instruments.BowedStringVoice"

        private val tags = arrayOf("physical", "strings", "bowed")

        override fun createPitchedVoice(): PitchedVoice = BowedStringVoice()

        override fun createPolyphonicInstrument(
            synth: Synthesizer,
            numVoices: Int,
        ): PolyphonicInstrument {
            return BowedStringInstrument(synth = synth, numStrings = numVoices)
        }

        override fun getTags(presetIndex: Int): Array<String> = tags
    }
}
