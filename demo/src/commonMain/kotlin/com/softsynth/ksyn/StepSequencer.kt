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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.Volatile

/**
 * Plays a loop of 16th notes.
 *
 * Each step is a command that is run by the synthesizer at the time of the step, and that schedules the next one.
 * So the timing is steady even when the user interface is busy.
 *
 * @param onStep called by the synthesizer for every step with the index of the step and its time in seconds
 */
class StepSequencer(
    private val synth: Synthesizer,
    val numSteps: Int,
    private val onStep: (step: Int, time: Double) -> Unit,
) {
    private var tempoState by mutableIntStateOf(DEFAULT_TEMPO)

    /** In beats per minute. A change takes effect after the current step. */
    var tempo: Int
        get() = tempoState
        set(value) {
            tempoState = value.coerceIn(MIN_TEMPO, MAX_TEMPO)
        }

    var isRunning by mutableStateOf(false)
        private set

    private var latestStep by mutableIntStateOf(0)

    /** The step that is playing, or -1 when stopped. */
    val currentStep: Int
        get() = if (isRunning) latestStep else -1

    /** This changes when stopped, so that a step that was already scheduled will be ignored. */
    @Volatile
    private var runCount = 0

    /** Play from the first step. */
    fun start() {
        if (isRunning) return
        val run = ++runCount
        latestStep = 0
        isRunning = true
        synth.queueCommand { schedule(run, 0, synth.currentTime + START_DELAY) }
    }

    fun stop() {
        runCount++
        isRunning = false
    }

    private fun schedule(run: Int, step: Int, time: Double) {
        synth.scheduleCommand(time) {
            if (run == runCount) {
                latestStep = step
                onStep(step, time)
                schedule(run, (step + 1) % numSteps, time + (60.0 / (tempo * STEPS_PER_BEAT)))
            }
        }
    }

    companion object {
        const val MIN_TEMPO = 40
        const val DEFAULT_TEMPO = 120
        const val MAX_TEMPO = 240
        const val STEPS_PER_BEAT = 4
        private const val START_DELAY = 0.02
    }
}
