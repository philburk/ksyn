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

/**
 * Decide which note a monophonic instrument should play when several keys are held.
 *
 * The newest note is played. When it is released, the instrument returns to the most recent note
 * that is still held, so it only stops when every note has been released.
 *
 * This only keeps track of the notes. It does not play them. After calling [noteOff],
 * wait until all the events for that time have been handled and then call [resolve].
 * That way, when a chord is released all at once, the instrument just stops.
 * It does not jump through the other notes of the chord.
 *
 * The methods that change the notes should all be called from the same thread or coroutine.
 */
class HeldNotes {

    /** A note that was started by a noteOn. The [tag] identifies the note until its noteOff. */
    data class Note(
        val tag: Int,
        val pitch: Double,
        val amplitude: Double,
        val articulation: Articulation = Articulation.NORMAL,
    )

    /** What the instrument should do after some notes were released. */
    sealed interface Action {
        /** Leave the current note alone. */
        data object Continue : Action

        /** No other note is held so release the note that has the tag [tag]. */
        data class Stop(val tag: Int) : Action

        /** Change to this [note], which is still held. */
        data class Return(val note: Note) : Action
    }

    // Oldest first. This list is replaced, not modified, so that isHeld() can be called from any thread.
    private var notes: List<Note> = emptyList()

    /** The note that was played most recently, until it is stopped. */
    var current: Note? = null
        private set

    private val isCurrentReleased: Boolean
        get() = current != null && notes.none { it === current }

    /**
     * Add a note, which becomes the [current] note.
     *
     * @return true if the previous note was released and nothing else was held,
     *         so it must be stopped before this note is started
     */
    fun noteOn(note: Note): Boolean {
        val mustStopFirst = isCurrentReleased && findNoteToReturnTo() == null
        // Copy the note because it is compared by identity, and the caller might use it twice.
        val added = note.copy()
        notes = notes.filter { it.tag != note.tag } + added
        current = added
        return mustStopFirst
    }

    /** Remove the note with this tag. Call [resolve] afterwards. */
    fun noteOff(tag: Int) {
        notes = notes.filter { it.tag != tag }
    }

    /** Decide what to do after [noteOff]. Returning to a note makes it the [current] note. */
    fun resolve(): Action {
        val released = current
        if (released == null || !isCurrentReleased) return Action.Continue
        val next = findNoteToReturnTo()
        current = next
        return if (next != null) Action.Return(next) else Action.Stop(released.tag)
    }

    /** Forget all of the notes. */
    fun clear() {
        notes = emptyList()
        current = null
    }

    fun isHeld(tag: Int): Boolean = notes.any { it.tag == tag }

    private fun findNoteToReturnTo(): Note? = notes.lastOrNull { !endsByItself(it.articulation) }

    /** A short note is finished even if its key is still down. */
    private fun endsByItself(articulation: Articulation): Boolean = when (articulation) {
        Articulation.STACCATO,
        Articulation.STACCATISSIMO,
        Articulation.PIZZICATO,
        Articulation.SNAP -> true
        else -> false
    }
}
