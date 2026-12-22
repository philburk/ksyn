/*
 * Copyright 2010 Phil Burk, Mobileer Inc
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
package com.softsynth.ksyn //import com.softsynth.engine.SynthesisEngine;

/**
 * KSyn Synthesizer for Kotlin and Java.
 * Use this factory class to create a synthesizer. This code demonstrates
 * how to start playing a sine wave:
 *
 * <pre>`
 * // Create a context for the synthesizer.
 * synth = KSyn.createSynthesizer()
 *
 * // Start synthesizer using default stereo output at 44100 Hz.
 * synth.start()
 *
 * // Add a tone generator.
 * synth.add( osc = new SineOscillator() )
 * // Add a stereo audio output unit.
 * synth.add( lineOut = new LineOut() )
 *
 * // Connect the oscillator to both channels of the output.
 * osc.output.connect( 0, lineOut.input, 0 )
 * osc.output.connect( 0, lineOut.input, 1 )
 *
 * // Set the frequency and amplitude for the sine wave.
 * osc.frequency.set( 345.0 )
 * osc.amplitude.set( 0.6 )
 *
 * // We only need to start the LineOut. It will pull data from the oscillator.
 * lineOut.start()
 *
 * // Render audio and return it in an AudioBuffer.
 * val buffer = synth.renderBuffer()
`*  </pre>
 *
 * @author Phil Burk (C) 2010 Mobileer Inc
 */

// Use a typealias to identify data that is an audio signal.
typealias AudioSample = Float
typealias AudioBuffer = FloatArray
@Suppress("NOTHING_TO_INLINE")
inline fun Number.toSample(): AudioSample = this.toFloat()

object KSyn {
    // Update these for every release.
    // The version numbers were reset when porting from JSyn to KSyn.
    // The top level build.gradle.kts reads the MAJOR, MINOR and REVISION numbers from this file
    // and uses them for the version of the published libraries. So keep them as simple constants.
    private const val VERSION_MAJOR = 1
    private const val VERSION_MINOR = 3
    private const val VERSION_REVISION = 6
    const val BUILD_NUMBER: Int = 475
    private val BUILD_DATE = "2026-12-01"

    // These are built from the updated values.
    val VERSION: String = (VERSION_MAJOR.toString() + "." + VERSION_MINOR + "."
            + VERSION_REVISION)
    val VERSION_CODE: Int = ((VERSION_MAJOR shl 16) + (VERSION_MINOR shl 8)
            + VERSION_REVISION)
    val VERSION_TEXT: String = ("V" + VERSION + " (build " + BUILD_NUMBER + ", "
            + BUILD_DATE + ")")

    public fun createSynthesizer(): Synthesizer {
        return com.softsynth.ksyn.engine.SynthesisEngine();
    }

    const val ZERO: AudioSample = 0.0f
    const val ONE: AudioSample = 1.0f
}
