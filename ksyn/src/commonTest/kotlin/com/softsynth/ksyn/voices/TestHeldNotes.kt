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

import com.softsynth.ksyn.voices.HeldNotes.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TestHeldNotes {
    private val held = HeldNotes()

    private fun note(tag: Int, articulation: Articulation = Articulation.NORMAL) =
        HeldNotes.Note(tag, tag.toDouble(), 0.5, articulation)

    @Test
    fun testReturnsToMostRecentHeldNote() {
        assertFalse(held.noteOn(note(60)))
        assertFalse(held.noteOn(note(62)))
        assertFalse(held.noteOn(note(64)))
        held.noteOff(64)
        assertEquals(Action.Return(note(62)), held.resolve())
        assertEquals(Action.Continue, held.resolve(), "Should only return once")
        held.noteOff(62)
        assertEquals(Action.Return(note(60)), held.resolve())
        held.noteOff(60)
        assertEquals(Action.Stop(60), held.resolve())
        assertEquals(Action.Continue, held.resolve(), "Should only stop once")
        assertNull(held.current)
    }

    @Test
    fun testReleasingSilentNoteChangesNothing() {
        held.noteOn(note(60))
        held.noteOn(note(62))
        held.noteOff(60)
        assertFalse(held.isHeld(60))
        assertEquals(Action.Continue, held.resolve())
        held.noteOff(99)
        assertEquals(Action.Continue, held.resolve(), "Unknown note should be ignored")
        held.noteOff(62)
        assertEquals(Action.Stop(62), held.resolve())
    }

    @Test
    fun testChordReleasedAtOnceJustStops() {
        for (tag in listOf(60, 64, 67)) held.noteOn(note(tag))
        for (tag in listOf(67, 64, 60)) held.noteOff(tag)
        assertEquals(Action.Stop(67), held.resolve())
        assertEquals(Action.Continue, held.resolve())
    }

    @Test
    fun testRepeatedTagBecomesNewest() {
        held.noteOn(note(60))
        held.noteOn(note(62))
        assertFalse(held.noteOn(note(60)))
        held.noteOff(60)
        assertEquals(Action.Return(note(62)), held.resolve(), "One noteOff should release the repeated note")
    }

    @Test
    fun testNewNoteBeforeResolve() {
        held.noteOn(note(60))
        held.noteOff(60)
        assertTrue(held.noteOn(note(60)), "Nothing was held so the first note must be stopped")
        assertEquals(Action.Continue, held.resolve())

        held.noteOn(note(62))
        held.noteOff(62)
        assertFalse(held.noteOn(note(64)), "Another note was still held")
        assertEquals(Action.Continue, held.resolve())
    }

    @Test
    fun testDoesNotReturnToNoteThatEndsByItself() {
        for (articulation in listOf(
            Articulation.STACCATO, Articulation.STACCATISSIMO, Articulation.PIZZICATO, Articulation.SNAP
        )) {
            held.clear()
            held.noteOn(note(60, articulation))
            held.noteOn(note(62))
            held.noteOff(62)
            assertEquals(Action.Stop(62), held.resolve(), "$articulation")
            assertTrue(held.isHeld(60))
            held.noteOff(60)
            assertEquals(Action.Continue, held.resolve(), "$articulation")
        }
    }

    @Test
    fun testClear() {
        held.noteOn(note(60))
        held.noteOn(note(62))
        held.clear()
        assertFalse(held.isHeld(60))
        held.noteOff(62)
        assertEquals(Action.Continue, held.resolve())
    }
}
