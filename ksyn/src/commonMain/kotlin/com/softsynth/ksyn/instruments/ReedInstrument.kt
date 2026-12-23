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
import com.softsynth.ksyn.unitgen.ModalBody
import com.softsynth.ksyn.voices.MonophonicInstrument

/**
 * Reed instrument with a single [ReedVoice] followed by a [ModalBody].
 *
 * A wind instrument does not have a vibrating wooden body like a violin.
 * But it does have formants, which are resonances that stay at the same frequency when the pitch changes.
 * They are strongest in the double reeds, and make an oboe sound nasal.
 *
 * When notes overlap, the new note takes over the voice.
 * Releasing the old note after that does not stop the new note.
 * Releasing the new note first makes a slur back to the old note, so you can play trills.
 */
class ReedInstrument private constructor(
    synth: Synthesizer,
    val reedVoice: ReedVoice,
    val modalBody: ModalBody,
) : MonophonicInstrument(
    synth = synth,
    voice = reedVoice,
    sharedProcessor = modalBody,
) {
    constructor(synth: Synthesizer) : this(synth, ReedVoice(), ModalBody(REED_MODES))

    init {
        usePreset(0)
    }

    override fun usePreset(presetIndex: Int) {
        super.usePreset(presetIndex)
        val preset = ReedVoice.PRESETS[presetIndex % ReedVoice.PRESETS.size]
        modalBody.bodySize.set(preset.bodySize)
        modalBody.bodyMix.set(preset.bodyMix)
    }

    companion object {
        /** The two main formants of an oboe, at a body size of 1.0. */
        private val REED_MODES = listOf(
            ModalBody.Mode(frequency = 1100.0, q = 1.5, gain = 0.60),
            ModalBody.Mode(frequency = 2900.0, q = 2.5, gain = 0.45),
        )
    }
}
