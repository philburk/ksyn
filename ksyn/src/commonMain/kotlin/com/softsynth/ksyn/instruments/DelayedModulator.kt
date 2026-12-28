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

import com.softsynth.ksyn.unitgen.SineOscillator
import kotlin.math.max
import kotlin.math.min

/**
 * Sine wave modulation, such as vibrato, that fades in after a delay and then fades out.
 *
 * This is calculated once per block, so the caller should interpolate between the values.
 * The methods must only be called in a synthesizer command or when generating audio.
 */
internal class DelayedModulator {
    private var isModulating = false
    private var delaySeconds = 0.0
    private var fadeSeconds = 1.0
    private var fade = 0.0
    private var phase = 0.0

    /** Start again with no modulation. */
    fun start(delaySeconds: Double, fadeSeconds: Double) {
        isModulating = true
        this.delaySeconds = delaySeconds
        this.fadeSeconds = fadeSeconds
        fade = 0.0
    }

    /** Fade out. */
    fun stop() {
        isModulating = false
    }

    /**
     * Advance by one block.
     * @param rate in Hz
     * @return value between -[depth] and +[depth]
     */
    fun next(blockSeconds: Double, rate: Double, depth: Double): Float {
        if (!isModulating) {
            fade = max(0.0, fade - (blockSeconds / FADE_OUT_SECONDS))
        } else if (delaySeconds > 0.0) {
            delaySeconds -= blockSeconds
        } else {
            fade = min(1.0, fade + (blockSeconds / fadeSeconds))
        }
        if (fade <= 0.0) return 0.0f

        phase += 2.0 * blockSeconds * rate // from -1.0 to +1.0 for fastSin()
        while (phase > 1.0) phase -= 2.0
        return (SineOscillator.fastSin(phase) * depth * fade).toFloat()
    }

    companion object {
        // Players start a note without vibrato and then add it.
        const val VIBRATO_DELAY = 0.25
        const val VIBRATO_FADE = 0.5

        private const val FADE_OUT_SECONDS = 0.2
    }
}
