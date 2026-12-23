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

package com.softsynth.ksyn.voices

import com.softsynth.ksyn.Synthesizer
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.toSample
import com.softsynth.ksyn.unitgen.UnitGenerator

/**
 * An instrument that can only play one note at a time, for example a flute or a clarinet.
 *
 * It keeps sounding as long as any note is held. A new note takes over the [voice].
 * When that note is released, the voice returns to the most recent note that is still held.
 * That makes it possible to play trills, and hides brief mistakes.
 *
 * The voice returns to a held note using [Articulation.LEGATO] so that it can change the pitch
 * without a new attack.
 *
 * This is a [PolyphonicInstrument] with one voice so it can be used in the same places.
 * But a plain [PolyphonicInstrument] with one voice forgets a note when another note takes its voice.
 *
 * @see HeldNotes
 */
open class MonophonicInstrument(
    synth: Synthesizer,
    val voice: PitchedVoice,
    sharedProcessor: UnitGenerator? = null,
) : PolyphonicInstrument(
    synth = synth,
    voices = arrayOf(voice),
    sharedProcessor = sharedProcessor,
) {
    private val heldNotes = HeldNotes()

    override fun noteOn(tag: Int, pitch: Double, amplitude: Double, timeStamp: TimeStamp?) {
        noteOn(tag, pitch, amplitude, timeStamp, Articulation.NORMAL)
    }

    override fun noteOn(
        tag: Int,
        pitch: Double,
        amplitude: Double,
        timeStamp: TimeStamp?,
        articulation: Articulation,
    ) {
        runAt(timeStamp) { ts ->
            val mustStopFirst = heldNotes.noteOn(HeldNotes.Note(tag, pitch, amplitude, articulation))
            if (mustStopFirst) {
                voice.noteOff(ts)
            }
            voiceAllocator.on(tag, pitch)
            voice.noteOn(pitch, amplitude, ts, articulation)
        }
    }

    override fun noteOff(tag: Int, timeStamp: TimeStamp?) {
        runAt(timeStamp) { ts ->
            heldNotes.noteOff(tag)
            // Wait for any other notes that start or stop at the same time.
            synth.scheduleCommand(ts) { resolveHeldNotes(ts) }
        }
    }

    private fun resolveHeldNotes(timeStamp: TimeStamp) {
        when (val action = heldNotes.resolve()) {
            HeldNotes.Action.Continue -> {}
            is HeldNotes.Action.Stop -> {
                voiceAllocator.off(action.tag)
                voice.noteOff(timeStamp)
            }
            is HeldNotes.Action.Return -> {
                val note = action.note
                voiceAllocator.on(note.tag, note.pitch)
                voice.noteOn(note.pitch, note.amplitude, timeStamp, Articulation.LEGATO)
            }
        }
    }

    /** This is ignored unless the note with this [tag] is the one that is sounding. */
    override fun setPort(tag: Int, portName: String, value: Double, timeStamp: TimeStamp?) {
        runAt(timeStamp) { ts ->
            voiceAllocator.findVoice(tag)?.setPort(portName, value.toSample(), ts)
        }
    }

    /** This is ignored unless the note with this [tag] is the one that is sounding. */
    override fun setPitchBend(tag: Int, value: Double, timeStamp: TimeStamp?) {
        runAt(timeStamp) { ts ->
            voiceAllocator.findVoice(tag)?.setPitchBend(value, ts)
        }
    }

    override fun allNotesOff(timeStamp: TimeStamp?) {
        runAt(timeStamp) { ts ->
            heldNotes.clear()
            voiceAllocator.allOff()
            voice.noteOff(ts)
        }
    }

    /** @return true if the note is held, even if another note is sounding */
    override fun isOn(tag: Int): Boolean = heldNotes.isHeld(tag)

    /**
     * Run the command at the time of the event, and not when it was requested,
     * because what it does depends on the notes that are held at that time.
     */
    private fun runAt(timeStamp: TimeStamp?, command: (TimeStamp) -> Unit) {
        val ts = timeStamp ?: TimeStamp(synth.currentTime)
        synth.scheduleCommand(ts) { command(ts) }
    }
}
