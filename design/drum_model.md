# Physical Model of Drums

This describes the drums in KSyn: how they work, what we learned while building them,
how to change their sound, and how much CPU time they use.

The goal was a kick, toms, congas and timbales that sound real, respond to how they are hit,
and are cheap enough to play a whole kit.

Recordings of single drum hits were measured to choose the settings.
They were only used for comparison. Nothing from them is in the code.

## Overview

    noteOn --> stick pulse --> bank of modes --> mixer --> out
           |                    ^       |          ^
           |                    +-------+          |
           |               energy raises pitch     |
           |                                       |
           +--> click of the stick ----------------+

Source files in the KSyn repository, under `ksyn/src/commonMain/kotlin/com/softsynth/ksyn`:

| File | Purpose |
|---|---|
| `instruments/DrumVoice.kt` | one drum, its ports and its articulations |
| `instruments/DrumPlayerControl.kt` | how the drum is hit, the presets, and most of the tuning constants |
| `unitgen/ModalResonator.kt` | the head: a bank of modes with a pitch glide |
| `dsp/ModeBank.kt` | the inner loop for the decaying sine waves |
| `dsp/ModeSet.kt` | frequency, decay and level of each mode |
| `dsp/MembraneModes.kt` | the modes of an ideal round head |
| `dsp/MalletPulse.kt` | force of the stick, hand or beater |
| `dsp/StickAttack.kt` | precalculated table for the click |

Only `DrumPlayerControl` and `StickAttack` are just for drums. `ModeBank`, `ModeSet`, `ModalResonator` and `MalletPulse`
can be used for anything that rings when it is struck, such as a marimba.

## Why Modes

A drum head vibrates in many patterns at once. Each pattern is a mode, and it sounds like one decaying sine wave.
The model adds 28 to 64 of them.

The other choice was a 2D waveguide mesh, which simulates waves moving across the head.
In simple timing loops it used 28% to 658% of a CPU core for one drum. The same test with modes used 0.1% to 0.6%.

Modes also let us set the frequency, level and decay time of each partial, so a drum can be matched to a recording.
The weak point is the start of the note, where a real drum has hundreds of modes. See The Click, below.

## The Head

Each mode is a point that rotates around the origin and gets closer to it on every frame:

    x' = (c * x) - (s * y) + (inputGain * input)
    y' = (s * x) + (c * y)
    output = sum of (outputGain * y')

This is accurate at low frequencies when using floats, it cannot become unstable,
and the frequency can change without changing the level.

### Frequencies

An ideal membrane has partials at 1, 1.59, 2.14, 2.30 and 2.65 times the lowest one. Real drums do not.
The air inside, the shell and the second head all move them:

| Drum | Strongest measured partials |
|---|---|
| Conga | 1, 1.3, 1.7, 2.4, 2.6 |
| Kick | 1, 1.5, 2.0, 2.4, 3.0, 3.4 |
| Tom | 1, 1.7, 1.9, 2.6, 3.3, 4.0 |
| Timbale | near 1, 2, 3, 4 and 5, with about 100 others |

So each preset lists its lowest partials. The upper ones are too close together to hear one at a time,
so they continue from the last one in the list with the spacing of an ideal membrane.

Two partials with almost the same frequency beat slowly. The low timbale has a pair at 1.985 and 2.006
that ring for more than two seconds. Without them it sounded choked.

### Pitch Glide

A hard hit stretches the head, which raises the pitch until the motion dies away.
The extra tension is proportional to the energy of the head, so once per block:

    pitchRatio = sqrt(1 + (tensionScale * energy))

A soft hit has almost no glide, and a loud roll stays sharp. The energy is limited so that a roll cannot go too far.
This idea is from Marogna, Avanzini and Bank.

The kick has the most glide, 6 semitones for the hardest hit. That only lasts for an instant.
The conga has almost none.

## The Hit

### Force

The stick is an impulse sent through two low pass filters. A hard stick, or a harder hit, makes a shorter pulse
with more high frequencies. This does not simulate the collision, so there is no equation to solve for every sample.

### Position

Each mode has a shape, and it is only moved if the stick hits a place where it moves.
In the center only the round modes are excited, which makes a thump. Near the edge it is brighter and thinner.

The levels in a preset are what you hear for a velocity of 0.8 at the normal position for that drum.
The code works backwards from the shapes to find how loud each mode is when it moves.
That makes the presets easy to match to a recording, but it caused two problems that needed limits:

* **Squeak** - Near the center only a few high modes move. They are too far apart to hide each other,
  so they squeaked. `hasDullCenter` stops them from being louder than normal.
* **Loud edge** - A timbale was so loud at the rim that it clipped. `maxEdgeBoost` limits that.

### The Click

A real drum has hundreds of high modes that die away quickly. Using a mode for each one would be expensive.
So 120 of them, from 350 to 14000 Hz, are added together once and saved in a table that all of the drums share.
A filter makes it duller for soft hits and soft sticks.

It is made from decaying sine waves because filtered noise sounded like breath when we tried that for the piano.

### Hitting a Ringing Drum

A hit adds to the motion that is already there, so rolls sound natural.
If the pitch is different, then the drum is faded out for 4 msec before it is retuned, to prevent a chirp.

## Articulations

| Articulation | On a conga | With a stick or beater |
|---|---|---|
| `MUTE` | one hand rests on the head | the same |
| `SNAP` | slap near the edge, leaving the hand on the head | rim shot, which rings |
| `MARCATO` | accent, 1.3 times the velocity | the same |

The others are played as `NORMAL`. Releasing a note does nothing, because lifting a stick does not stop a drum.

A hand takes energy from every mode, so the decay rates are added:

    1 / decay = (1 / drumDecay) + (1 / handDecay)

The hand decay is 0.2 seconds for `MUTE` and 0.14 seconds for `SNAP`.
In recordings of a conga, the partials decayed in about 0.13 to 0.29 seconds when muted, and 0.06 to 0.13 when slapped.
Because the hand is on the head, it also stops a drum that is already ringing.

The MIDI 2.0 Orchestral Profile has no code for `MUTE`, so it cannot be received from MIDI.

## One Instrument is One Drum

Three toms are three instruments. Then a hit on one tom never cuts off another one.
An instrument made by `DrumVoice.getVoiceDescription()` always has one voice, because every hit is on the same head.
A note with a different pitch retunes that drum.

`KSynInstrumentLibrary` keeps the melodic and the rhythm instruments apart, like General MIDI does.
Drums are in `rhythmVoiceDescriptions` and not in `voiceDescriptions`.

The "Rhythm Pattern" demo plays eight of these drums from a grid.

## Changing the Sound

These ports can be changed while playing:

| Port | Range | Effect |
|---|---|---|
| Amplitude | 0 to 2 | strength of the hit |
| Hardness | 0 to 1 | hard sticks are brighter |
| Position | 0 to 1 | from the center to the edge |
| Attack | 0 to 1 | level of the click |
| Decay | 0.05 to 4 | scales how long it rings |
| Damping | 0 to 2 | high partials decay faster, like a cloth on the head |
| Glide | 0 to 6 | semitones that the pitch falls after the hardest hit |

Amplitude, Hardness, Position and Attack take effect on the next hit. The others also change a drum that is ringing.

These are the presets:

| Preset | Modes | Hardness | Position | Attack | Glide |
|---|---|---|---|---|---|
| Kick | 32 | 0.35 | 0.3 | 0.15 | 6.0 |
| LowTom | 56 | 0.45 | 0.4 | 0.5 | 3.5 |
| MidTom | 56 | 0.5 | 0.4 | 0.5 | 3.5 |
| HighTom | 56 | 0.55 | 0.4 | 0.5 | 3.0 |
| Conga | 28 | 0.25 | 0.6 | 0.25 | 0.1 |
| LowTimbale | 64 | 0.6 | 0.5 | 0.7 | 2.0 |
| HighTimbale | 64 | 0.7 | 0.5 | 0.7 | 1.5 |

To add a drum, add a `DrumPreset` to `DrumPlayerControl.kt`:

1. Measure the frequency, level and decay time of the strongest partials in a recording, after the pitch has settled.
2. List them in the preset, relative to the lowest main partial.
3. Match the decay of the low partials first. If they are too short then the drum sounds choked.
4. Adjust the hardness and attack for the first 20 msec.
5. Listen to it at several velocities and positions, and in a roll. Problems are often only heard there.

The three toms share one list of partials and differ in decay, hardness and glide.
The two timbales have separate lists because they ring so differently.

## CPU Load

Measured on an M4 Pro at 44100 Hz, as a percentage of one core. The first column is the half second after one hit.

| Preset | One hit | Roll, 10 hits per second |
|---|---|---|
| Kick | 0.27% | 0.30% |
| Toms | 0.32% to 0.36% | 0.36% to 0.38% |
| Conga | 0.22% to 0.24% | 0.27% to 0.40% |
| Timbales | 0.35% to 0.38% | 0.38% to 0.41% |

Why it is efficient:

* Modes that have become silent are skipped, so the load falls as the sound decays.
* The mode shapes are only calculated when the position changes.
* The pitch of the modes is only updated when the glide has changed by about a third of a cent.
* The click is one table for all of the drums. It uses about 53 KB at 44100 Hz.
* A silent drum disables itself, so a large kit only uses CPU time for the drums that are ringing.

To reduce the load, lower `numModes` in the preset. The attack will sound less dense.

## Known Differences from the Recordings

* There was only one recording of each kind of hit. So how the tone changes with velocity and position comes from
  the physics and from listening.
* The recorded low timbale has a sharper spike in the first few msec. Its peak is about 7 dB higher, relative to its average level.
* The low timbale settles to its final pitch more slowly than the recording.
  It is about 17 cents sharp after 0.2 seconds, and the recording is already in tune.
* The recorded conga slap has a low sound near 88 Hz from the air inside the drum. In the model the hand stops that too.
* The low, mid and high toms are all based on one recorded tom.
* The rim shots and the muted kick, toms and timbales were not compared with recordings.

## Ideas for Later

* Xylophone, marimba and glockenspiel. These need the modes of a bar in place of `MembraneModes`,
  and a normal polyphonic instrument. Marimba also needs a tube resonator.
* Electric piano, with a pickup after the modes.
* A snare drum, with an extra unit for the wires.
* Cymbals. These are the hardest, because energy moves from the low modes to the high ones after the hit.
* Add drums to Syntona, after a new version of KSyn is published.

## Sources

* Avanzini and Marogna, 2010, a modular physically based approach to the sound synthesis of membrane percussion instruments:
  https://avanzini.di.unimi.it/downloads/publications/avanzini_taslp10.pdf
* Marogna, Avanzini and Bank, 2010, Energy Based Synthesis of Tension Modulation in Membranes:
  https://people.ece.cornell.edu/land/courses/ece5760/LABS/s2016/MarognaAvanziniBank_tension_modulation.pdf
* Bilbao and others, 2020, an overview of physical modeling methods:
  https://www.pure.ed.ac.uk/ws/files/121715237/cmj_ness_aam.pdf
