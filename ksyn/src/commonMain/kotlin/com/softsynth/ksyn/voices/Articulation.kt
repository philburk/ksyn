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
 * Musical articulations shared across instrument types so each articulation
 * has a single unique enum index.
 *
 * [NORMAL] is first (matching the MIDI 2.0 Orchestral Profile default when no
 * articulation is specified in a score).
 */
enum class Articulation(val displayName: String) {
    /** Default articulation when none is specified in a score. */
    NORMAL("Normal"),

    /** Con sordino: muted, veiled tone with reduced brightness and body resonance. */
    MUTE("Mute"),

    /** Short, detached stroke damped by keeping the bow on the string. */
    STACCATO("Staccato"),

    /** Short, bounced bow stroke where the bow lifts off the string to let it ring briefly. */
    SPICCATO("Spiccato"),

    /** Plucked note with natural string decay. */
    PIZZICATO("Pizzicato"),

    /** Sustained, full-value note. */
    TENUTO("Tenuto"),

    /** Son file (spun tone): slow crescendo swell and gradual fade. */
    SON_FILE("Son File"),

    /** Strong accented initial attack followed by a sustained body. */
    MARCATO("Marcato"),
}
