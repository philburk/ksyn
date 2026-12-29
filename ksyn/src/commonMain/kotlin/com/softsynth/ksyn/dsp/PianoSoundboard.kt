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

package com.softsynth.ksyn.dsp

import com.softsynth.ksyn.util.PseudoRandom
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Response of the soundboard of a piano, for commuted synthesis.
 *
 * The strings and the soundboard are linear, so their order can be swapped.
 * Striking a string with the response of the soundboard sounds the same as sending the
 * sound of the string through a soundboard, but it uses almost no CPU time.
 *
 * The tables are calculated once for each frame rate and then shared by all of the voices.
 */
internal class PianoSoundboard private constructor(private val frameRate: Double) {

    /**
     * What the hammer plays into the strings.
     *
     * This is a pulse that has been spread out in time by the soundboard. A sharp pulse sounds plucked.
     * It has the same energy at every frequency, so it does not make some notes louder than others.
     * Low strings need a longer pulse because the space between the echoes of a short one sounds plucked.
     */
    private val strikes = SPREAD_SCALES.map { calculateStrike(it) }

    fun strikeFor(pitch: Double): FloatArray = strikes[SPREAD_PITCHES.count { pitch >= it }]

    /**
     * Thump of the hammer hitting the piano, which is heard directly.
     *
     * It is a sum of decaying resonances. Filtered noise would sound breathy.
     */
    val knock: FloatArray = calculateKnock()

    private fun calculateStrike(scale: Double): FloatArray {
        var data = FloatArray((scale * STRIKE_DURATION * frameRate).toInt())
        data[0] = 1.0f
        // Each allpass filter turns a pulse into a series of echoes.
        for (seconds in SPREAD_DELAYS) {
            val delay = (scale * seconds * frameRate).toInt()
            val output = FloatArray(data.size)
            for (n in data.indices) {
                val past = if (n >= delay) data[n - delay] + (SPREAD_GAIN * output[n - delay]) else 0.0f
                output[n] = past - (SPREAD_GAIN * data[n])
            }
            data = output
        }
        // The heavy hammers of the low notes push the strings more slowly.
        val riseFrames = (scale - 1.0) * RISE_SECONDS * frameRate
        for (n in 0 until riseFrames.toInt()) data[n] *= (n / riseFrames).toFloat()
        fadeOut(data)
        return data
    }

    private fun calculateKnock(): FloatArray {
        val random = PseudoRandom(SEED) // always make the same piano
        val data = FloatArray((KNOCK_DURATION * frameRate).toInt())
        for (i in 0 until NUM_MODES) {
            val position = (i + (0.8 * random.random())) / NUM_MODES
            val frequency = LOWEST_MODE * (HIGHEST_MODE / LOWEST_MODE).pow(position)
            val sign = if (random.random() < 0.5) -1.0 else 1.0
            val level = sign * (0.5 + random.random()) * (frequency / LOWEST_MODE).pow(-MODE_SLOPE)
            // High resonances die away first.
            val seconds = LOWEST_MODE_DECAY * (frequency / LOWEST_MODE).pow(-MODE_DECAY_SLOPE)
            for (n in data.indices) {
                val time = n / frameRate
                data[n] += (level * 10.0.pow(-3.0 * time / seconds) * sin(2.0 * PI * frequency * time)).toFloat()
            }
        }
        // Set the RMS level of the first part to 1.0
        val loudFrames = (0.05 * frameRate).toInt()
        var sum = 0.0
        for (n in 0 until loudFrames) sum += data[n] * data[n]
        val scale = (1.0 / sqrt(sum / loudFrames)).toFloat()
        for (n in data.indices) data[n] *= scale
        fadeOut(data)
        return data
    }

    private fun fadeOut(data: FloatArray) {
        val fadeFrames = data.size / 4
        for (n in data.indices) data[n] *= min(1.0f, (data.size - n).toFloat() / fadeFrames)
    }

    companion object {
        private const val SEED = 88

        private const val STRIKE_DURATION = 0.1

        // These delays, in seconds, do not have a common factor so the echoes do not line up.
        private val SPREAD_DELAYS = doubleArrayOf(0.0011, 0.0023, 0.0037, 0.0059)
        private const val SPREAD_GAIN = 0.6f

        /** Length of the pulse for the notes below each of the pitches, and then for the rest. */
        private val SPREAD_SCALES = doubleArrayOf(2.2, 1.5, 1.0)
        private val SPREAD_PITCHES = doubleArrayOf(31.0, 41.0)
        private const val RISE_SECONDS = 0.01

        private const val KNOCK_DURATION = 0.8
        private const val NUM_MODES = 40
        private const val LOWEST_MODE = 48.0
        private const val HIGHEST_MODE = 1500.0
        private const val MODE_SLOPE = 0.6
        private const val LOWEST_MODE_DECAY = 1.3
        private const val MODE_DECAY_SLOPE = 0.35

        private var cached: PianoSoundboard? = null

        fun get(frameRate: Double): PianoSoundboard {
            val current = cached
            if (current != null && current.frameRate == frameRate) return current
            return PianoSoundboard(frameRate).also { cached = it }
        }
    }
}
