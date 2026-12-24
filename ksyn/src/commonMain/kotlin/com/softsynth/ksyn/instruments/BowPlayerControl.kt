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
import com.softsynth.ksyn.ports.UnitOutputPort
import com.softsynth.ksyn.unitgen.UnitFilter
import kotlin.math.max
import kotlin.math.min

/**
 * Hands of the player of a [BowedStringVoice].
 *
 * This passes the bow velocity from the input to the output.
 * It can stop the bow between two notes so that they do not sound like one long note.
 */
internal class BowPlayerControl : UnitFilter() {
    /** Finger damping for the string, which is only used while the bow is stopping. */
    val damping = UnitOutputPort("Damping")

    private var gain = 1.0f
    private var stopFrames = 0
    private var startSeconds = 0.02

    init {
        addPort(damping)
    }

    /**
     * Stop the bow, damp the string, and then start the bow again.
     *
     * This must only be called in a synthesizer command.
     *
     * @param stopSeconds time until the bow starts to move again, including the time to slow down
     * @param startSeconds time for the bow to return to full speed
     */
    fun changeBow(stopSeconds: Double, startSeconds: Double) {
        stopFrames = (stopSeconds * frameRate).toInt()
        this.startSeconds = startSeconds
    }

    override fun generate() {
        val inputs = input.getValues()
        val outputs = output.getValues()
        val slowStep = -(framePeriod / SLOW_DOWN_SECONDS).toFloat()
        val startStep = (framePeriod / startSeconds).toFloat()
        val dampings = damping.getValues()
        for (i in 0 until Synthesizer.FRAMES_PER_BLOCK) {
            if (stopFrames > 0) {
                stopFrames--
                gain = max(gain + slowStep, 0.0f)
                dampings[i] = 1.0f - gain
            } else {
                gain = min(gain + startStep, 1.0f)
                dampings[i] = 0.0f
            }
            outputs[i] = inputs[i] * gain
        }
    }

    companion object {
        private const val SLOW_DOWN_SECONDS = 0.004
    }
}
