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
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The short click when a stick hits a drum.
 *
 * A drum has hundreds of high modes that are too close together to hear one at a time, and die away quickly.
 * They would use a lot of CPU time, so they are added together once and saved in a table.
 * They are decaying sine waves because filtered noise sounds breathy.
 *
 * The table is calculated once for each frame rate and then shared by all of the drums.
 */
internal class StickAttack private constructor(private val frameRate: Double) {
    val table: FloatArray = calculate()

    private fun calculate(): FloatArray {
        val random = PseudoRandom(SEED) // always make the same click
        val data = FloatArray((DURATION * frameRate).toInt())
        for (i in 0 until NUM_MODES) {
            val place = (i + random.random()) / NUM_MODES
            val frequency = LOWEST_MODE * (HIGHEST_MODE / LOWEST_MODE).pow(place)
            val seconds = LOWEST_DECAY * (frequency / LOWEST_MODE).pow(-DECAY_SLOPE)
            val radius = 10.0.pow(-3.0 / (seconds * frameRate))
            val c = radius * cos(2.0 * PI * frequency / frameRate)
            val s = radius * sin(2.0 * PI * frequency / frameRate)
            var x = if (random.random() < 0.5) -1.0 else 1.0
            x *= 0.5 + random.random()
            var y = 0.0
            for (n in data.indices) {
                data[n] += y.toFloat()
                val next = (c * x) - (s * y)
                y = (s * x) + (c * y)
                x = next
            }
        }
        // Set the RMS level of the first part to 1.0
        val loudFrames = (0.005 * frameRate).toInt()
        var sum = 0.0
        for (n in 0 until loudFrames) sum += data[n] * data[n]
        val scale = (1.0 / sqrt(sum / loudFrames)).toFloat()
        val fadeFrames = data.size / 4
        for (n in data.indices) data[n] *= scale * min(1.0f, (data.size - n).toFloat() / fadeFrames)
        return data
    }

    companion object {
        private const val SEED = 41
        private const val DURATION = 0.3
        private const val NUM_MODES = 120
        private const val LOWEST_MODE = 350.0
        private const val HIGHEST_MODE = 14000.0
        private const val LOWEST_DECAY = 0.35
        private const val DECAY_SLOPE = 0.2

        private var cached: StickAttack? = null

        fun get(frameRate: Double): StickAttack {
            val current = cached
            if (current != null && current.frameRate == frameRate) return current
            return StickAttack(frameRate).also { cached = it }
        }
    }
}
