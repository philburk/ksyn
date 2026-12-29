# Physical Model of a Piano

This describes the piano in KSyn: how it works, what we learned while building it,
how to change its sound, and how much CPU time it uses.

The goal was to sound very much like a piano without too much CPU load or code complexity.

The numbers labeled "Bösendorfer" were measured from recordings of single notes at three velocities.
The recordings were only used for comparison. Nothing from them is in the code.

## Overview

    for each voice:

      other voices --> bridge (sympathetic resonance)
                         |
                         v
      hammer --+--> waveguide 1 (slow decay) --+-------------------------> mixer --> out
               |                               |                             ^
               +--> waveguide 2 (fast decay) --+--> longitudinal waves ------+
                                                                             |
      knock -----------------------------------------------------------------+

Source files in the KSyn repository, under `ksyn/src/commonMain/kotlin/com/softsynth/ksyn`:

| File | Purpose |
|---|---|
| `instruments/PianoInstrument.kt` | polyphonic instrument with a shared bridge |
| `instruments/PianoVoice.kt` | one note, and the presets |
| `instruments/PianoPlayerControl.kt` | hammer, dampers, pedal, and most of the tuning constants |
| `dsp/PianoSoundboard.kt` | precalculated tables for the hammer pulse and the knock |
| `instruments/PianoBridge.kt` | sympathetic resonance |
| `unitgen/LongitudinalWaves.kt` | phantom partials |
| `unitgen/StiffStringResonator.kt` | one waveguide |
| `unitgen/FilterComb.kt` | tuned feedback delay, the base class of the waveguide |
| `dsp/DispersionFilter.kt` | stiffness |
| `dsp/BridgeFilter.kt` | makes the partials uneven |

## The String

A waveguide is a delay line with feedback. The delay is one period of the note.
These filters are inside the loop, so a small effect is repeated for every trip around the string:

    y = x + (loopGain * bridge(dispersion(loss(delay(y)))))

* **Fractional delay** - A first-order all-pass sets the exact tuning. It has a flat gain.
  The delay of all of the other filters is subtracted, so the fundamental stays in tune.
  Notes from A0 to A7 are within about 0.5 cents.
* **Loss** - A one-pole low pass filter makes the upper partials decay faster.
* **Dispersion** - Models the stiffness.
* **Bridge** - Makes each partial a little different.

### Stiffness

A piano string is a stiff steel wire. High frequencies travel faster along it than low frequencies,
so the upper partials are sharp:

    partialFrequency(n) = n * f0 * sqrt((1 + B*n*n) / (1 + B))

B is the inharmonicity. Without it the piano sounds more like a nylon string.

A cascade of identical first-order all-pass filters delays the low frequencies more than the high ones.
There are 8 stages for the lowest notes, 4 in the middle and 2 in the treble.
At the start of a note, we search for the coefficient that puts one upper partial, near 4500 Hz
but no higher than the 16th, at the right frequency. The others are then close.
This search is slow, so it is not repeated for a small pitch bend.

This formula for B is lowest around C2 and highest in the treble:

    B = min(0.01, exp(0.0926*pitch - 13.64)) + exp(-0.104*pitch - 6.82)

| Note | Bösendorfer | Model |
|---|---|---|
| C1 | 4.7e-5 | 1.0e-4 |
| C2 | 4.7e-5 | 5.9e-5 |
| C3 | 1.0e-4 | 1.1e-4 |
| C4 | 3.2e-4 | 3.2e-4 |

### Polarization, and Why There Are Two Waveguides

Our first version had one waveguide for the low notes. Every partial had a steady exponential decay
and the notes sounded dull. The partials of a real piano beat, and many decay quickly and then slowly.

There are two causes:

* **Polarization** - A string can move up and down or from side to side.
  The hammer pushes it up and down, which moves the bridge easily, so that motion is loud and decays quickly.
  The bridge resists the sideways motion, so that is quieter and rings longer.
* **Several strings** - Most notes have two or three strings that are not exactly in tune.
  When they move together they push the bridge and lose energy. When they move in opposite directions they do not.

In both cases the motions are coupled at the bridge. Two coupled vibrations can be described as two independent ones,
called normal modes, with different frequencies and decay times.
So we use two independent waveguides for every note and do not have to calculate the coupling.
We cannot tell from the recordings which of the two causes is responsible, and the model does not need to know.

| | Waveguide 1 | Waveguide 2 |
|---|---|---|
| Decay | slow | fast |
| Level | 0.45 up to C3, then lower | 1.0 minus the other |
| Detune | down | up |
| Stiffness | B | 1.1 * B |
| Brightness | slightly more | slightly less |

The two are more different for high notes. A C6 falls almost 30 dB in the first half second and then rings quietly.

We tried three strings instead of two. It was hard to hear a difference.

### Uneven Partials

Two waveguides that only differ in tuning are too regular, because the beats speed up smoothly with partial number.
On a real piano the bridge moves more easily at some frequencies than at others.

`BridgeFilter` imitates that with a weak echo inside the loop. It shifts the tuning and the decay of each partial
by a different amount. Each waveguide has a different echo, at 0.31 and 0.43 of the period.
Its gain is never above 1.0, so it cannot make the loop unstable.

This table shows how far the partials stray from a steady decay. It is the RMS in dB, for the first 16 partials over 3 seconds:

| Note | Bösendorfer | One waveguide (C3 and C4 had two) | Final model |
|---|---|---|---|
| C1 | 1.0 | 0.1 | 1.3 |
| C2 | 4.5 | 0.1 | 3.6 |
| C3 | 3.6 | 3.1 | 3.0 |
| C4 | 3.9 | 3.6 | 3.4 |

The numbers for C3 and C4 did not improve, but the pattern is now irregular, which sounds better.

## Hammer and Soundboard

### Commuted Synthesis

The string and the soundboard are both linear, so their order can be swapped.
Instead of filtering the sound of the string with a soundboard, we hit the string with the response of the soundboard.
That is a table that is only played at the start of the note, so it is almost free.

Our table is not a recording. It is a pulse that has been spread out by four all-pass filters.
The result has nearly equal energy at all frequencies, so it does not make some notes louder than others.

So the table has one of the two effects of a soundboard:

* **Spreading the strike out in time** - Yes. This is what stops it from sounding plucked.
* **Resonances** - No. A real soundboard makes some frequencies louder than others, for every note.
  Our knock has resonances, but it goes straight to the output and does not change the tone of the strings.

### Avoiding a Plucked Sound

This was the hardest part. These things made the notes sound plucked:

* **A sharp attack.** A Bösendorfer C1 takes about 15 msec to build up. The lowest notes use a table that is
  2.2 times longer and that fades in. Otherwise there is a gap between the echoes of the pulse.
* **Too many upper partials**, and a weak fundamental.
* **Upper partials that decay too quickly.**
* **No knock.** A real piano has a thump from the hammer and the case.

The knock is a sum of 40 decaying sine waves between 48 and 1500 Hz that goes straight to the output.
We first used filtered noise, but it sounded like the breath of a flute.

### Hammer Tone

The hammer is a one-pole filter, with a slope of -6 dB per octave, followed by two low pass filters for the felt.

* The felt is compressed by a hard strike and gets stiffer. So the cutoff rises with velocity and with `Hardness`.
  This is why loud notes are brighter, and not just louder.
* Above F#4 the cutoff falls by an octave per octave.
* Velocity changes the tone less in the treble.
* Around F5 the upper partials get weaker more gradually, so one of the felt filters is moved out of the way.

### Strike Position

The hammer hits the string near one end. A partial with a node there is weak.
We subtract a delayed copy of the pulse. The delay is 0.115 of the period up to C4, and rises to 0.19 at C5.
The copy has a gain of 0.85, so the weakest partials are not silent.

The strike position is powerful. Partials 5 to 8 were 5 dB too weak in the octave above C3.
Raising the hardness did not help because the position was cancelling those partials.

## Longitudinal Waves

When a string moves sideways it gets a little longer, so its tension follows the square of the motion.
That shakes the string along its length. Compression waves travel much faster than sideways waves,
so their resonances are at much higher frequencies.

The recordings have peaks that are not part of the series of partials. The strongest ones were:

| Note | Multiple of the fundamental | Medium velocity | Loud |
|---|---|---|---|
| C1 | 24.12 | -27 dB | -21 dB |
| C2 | 21.1 | -35 dB | -30 dB |
| C3 | 15.05 | -35 dB | -26 dB |
| C4 | 13.1 | -42 dB | -36 dB |

(The levels are relative to the strongest partial. C2 also had a peak at 50.8 that was about 4 dB stronger.)

The peaks grow faster than the note, which is what the theory predicts. They add a metallic edge to loud low notes.

The model is simple:

1. Add the two waveguides and square the sum. This makes sums of the partials, which are slightly flat
   compared to the nearest real partial, so they beat with it. These are called phantom partials.
2. Pass that through two resonators, at the longitudinal frequency and twice that.

The frequency is `790 * 2^((pitch - 24) / 17)` Hz. This was fitted to the peaks for C1, C3 and C4.
In the model, the level compared to the whole note is about -24 dB for a medium C1 and -19 dB for a loud one.
It is off for notes above E4.

## Sympathetic Resonance

Strings that are not damped ring when other notes share some of their partials.
The effect is very small in a recording of one note, because nearly all of the other strings are damped.

To hear it, press C3 without making a sound and then play a short C4 or G4. C3 will keep ringing.
A short C#4 has almost no effect.

`PianoBridge` adds up the motion of all the strings. Each undamped voice is driven by the motion of the others, from
the previous block of 8 frames. The knock and the longitudinal waves are not included.

This is what was left about half a second after a short note, with `Resonance` = 0.5:

| Held silently | Short note | Level compared to the note |
|---|---|---|
| C3 | C4 | -40 dB |
| C3 | G4 | -35 dB |
| C3 | C#4 | -59 dB |
| C2 | C3 | -36 dB |

### Stability

Strings that feed each other could blow up. So the gain into each waveguide is:

    0.8 * resonance * (1 - loopGain) / (number of other undamped voices)

A waveguide can amplify its input by at most `1 / (1 - loopGain)`, and the levels of the two waveguides add up to 1.0.
So the total gain of all the paths into a voice is never more than 0.8, whatever the delays are.
If the constant 0.8 is changed, it must stay below 1.0.

### Limits

* Only notes that have been played can resonate. On a real piano the pedal frees all of the strings.
  Modeling that would need many more waveguides.
* A silent voice keeps running while its key is held, so that it can resonate.

## How to Change the Sound

### Ports

These are ports of `PianoInstrument`, so they can be changed while playing. The values are for the Grand preset.

| Port | Grand | Effect of raising it |
|---|---|---|
| `Hardness` | 0.5 | Harder felt. Brighter attack, and too much sounds plucked. 0.33 raises the cutoff by an octave |
| `Brightness` | 0.88 | The upper partials ring longer. Affects the sustain more than the attack |
| `Decay` | 1.0 | Scales how long the notes ring |
| `Detune` | 0.7 | Cents up for one waveguide and down for the other. 9.0 is a honky-tonk piano |
| `Stiffness` | 1.0 | Scales the inharmonicity. 0.0 sounds like nylon, 1.8 like a small upright |
| `Knock` | 0.5 | Louder thump from the hammer |
| `Resonance` | 0.7 | Stronger sympathetic resonance |
| `SustainPedal` | 0.0 | The dampers are lifted above 0.5 |

`Hardness` and `Brightness` are easy to confuse. `Hardness` sets how strong the upper partials are at the start.
`Brightness` sets how long they last.

The presets are a list of these values in `PianoVoice.kt`. They share the tables, so a new preset uses almost no memory.

### Constants

These need a change to the source code. They are in `PianoPlayerControl.kt` unless noted.

| To change | Adjust |
|---|---|
| Brightness of the bass and middle | `BASS_CUTOFF` |
| Brightness of the treble | `TREBLE_PITCH`, where the cutoff starts to fall |
| Brightness around F5 | `GRADUAL_CUTOFF_OCTAVES`, `GRADUAL_SPREAD_OCTAVES`, `GRADUAL_WIDTH` |
| How much velocity changes the tone | `BASS_VELOCITY_OCTAVES`, `TREBLE_VELOCITY_OCTAVES` |
| Which partials are weak or strong | `BASS_STRIKE_POSITION`, `TREBLE_STRIKE_POSITION`. Weakest near partial 1/position |
| How weak those partials are | `REFLECTION`. Lower is more even |
| Length of the bass and treble notes | `BASS_DECAY`, then `DECAY_HALVING_SEMITONES` for the slope |
| Strength of the quick-then-slow decay | `SLOW_DECAY_RATIO`, `FIRST_LEVEL` |
| ... for high notes only | `RATIO_DOUBLING_SEMITONES`, `LEVEL_HALVING_SEMITONES` |
| Balance between low and high notes | `LEVEL_DOUBLING_SEMITONES`, `TREBLE_BOOST_SEMITONES` |
| How quickly the dampers work | `BASS_DAMPED_DECAY` |
| How lively the partials are | `BRIDGE_TUNING_SPREAD`, `BRIDGE_LOSS_SPREAD` in `StiffStringResonator.kt` |
| Metallic edge of loud low notes | `LONGITUDINAL_LEVEL` in `PianoVoice.kt` |
| Softness of the attack | `SPREAD_SCALES`, `SPREAD_PITCHES`, `RISE_SECONDS` in `PianoSoundboard.kt` |
| Tone of the knock | `LOWEST_MODE`, `HIGHEST_MODE`, `MODE_SLOPE` in `PianoSoundboard.kt` |

### Common Problems

| If it sounds | Try |
|---|---|
| Plucked | Lower the cutoff. For low notes, use a longer spread. Check that the upper partials do not decay too quickly |
| Dull at the start | Raise the hardness or the cutoff. If that does not help, check the strike position |
| Dull later in the note | Raise the brightness |
| Static or synthetic | Raise the bridge spreads. More detune also helps, but it makes the beats regular |
| Sour in the bass | Lower `BRIDGE_TUNING_SPREAD`. It makes the second partial of A1 about 11 cents sharp |
| Too metallic when loud | Lower `LONGITUDINAL_LEVEL` |
| Breathy | Do not use noise in the hammer or the knock |

### Tips for Tuning

* Compare with recordings of many notes, not just the Cs. One note can be unusual.
* Compare at the same velocity. The keyboard in the KSyn demo always plays at 0.5, but the
  hammer constants are for 0.6, so the demo sounds duller than you might expect.
* Measure groups of partials (1, 2, 3-4, 5-8, 9-16 and 17-32) relative to the total,
  both at the start of the note and later. That separates problems with the hammer from problems with the string.
* Then listen. Alternate the recording and the model, note by note, at the same loudness.

## CPU Efficiency

Measured with the JVM on an Apple M4 Pro at 44100 Hz, as a percentage of real time on one core.
The numbers vary by about 10% between runs, and more when the code has just started.
We have not measured it on the web or on Android.

| | CPU |
|---|---|
| One piano voice, C6 | 0.30% |
| One piano voice, middle and low notes | 0.38 to 0.40% |
| One `BowedStringVoice`, for comparison | 0.65 to 0.70% |
| `PianoInstrument` with 16 notes ringing | 13% |
| The same with no sympathetic resonance | 13% |

A voice in an instrument costs more than a voice alone. We measured 16 ringing voices in several ways:

| Per voice, with 16 voices | CPU | Added |
|---|---|---|
| Voices alone | 0.52% | |
| With 8 controls connected to every voice, like the ports of an instrument | 0.60% | 0.08% |
| In a plain `PolyphonicInstrument` | 0.75% | 0.15% |
| In a `PianoInstrument`, which adds the bridge | 0.79% | 0.04% |

Most of the extra time is in `PolyphonicInstrument`, and `BowedStringInstrument` also has extra overhead.
We do not know what causes the 0.15%. A profiler would be the next step.

Why it is efficient:

* The hammer and soundboard are tables, and there is no filter for the body.
* The tables are calculated once and shared. They use about 225 KB at 44100 Hz.
* The coupling between the two waveguides is not calculated.
* The filters are designed at the start of a note, not for every block.
* High notes use fewer dispersion stages, and no longitudinal waves. Notes above F#5 have no bridge filter.
* The bridge does nothing unless at least two voices are sounding.
* A voice disables itself when it is quiet. After a note is released that takes less than a second,
  except for the highest notes, which have no dampers.

Each voice uses about 40 KB for its delay lines.

To reduce the load, these are the easiest changes:

1. Use fewer voices. 8 is enough for most music without the pedal.
2. Reduce `BASS_STAGES` and `MIDDLE_STAGES` in `StiffStringResonator.kt`. The upper partials will be less accurate.
3. Lower `HIGHEST_LONGITUDINAL_PITCH` in `PianoVoice.kt`.

Using one waveguide for each note would save the most, but it sounds much worse.

## Known Differences from the Bösendorfer

This is the change in level from the start of the note, in dB:

| Note | 0.5 sec, Bösendorfer / model | 1.0 sec | 2.6 sec |
|---|---|---|---|
| C1 | -1 / -1 | -2 / -3 | -6 / -10 |
| C2 | -3 / -3 | -6 / -5 | -15 / -11 |
| C3 | -5 / -5 | -10 / -8 | -20 / -15 |
| C4 | -12 / -7 | -17 / -15 | -33 / -24 |
| C5 | -11 / -15 | -24 / -23 | -27 / -35 |
| C6 | -28 / -29 | -38 / -33 | -45 / -54 |

* C1 fades a little too quickly, and its fundamental is too strong. A real soundboard barely radiates 33 Hz.
* The hammer table has no soundboard resonances. On a real piano the levels of neighboring partials are more uneven.
* From C4 to B4, partials 9 to 16 are 8 to 10 dB too strong. They are quiet, and it sounded good, so we left them.
* The Upright and HonkyTonk presets were not compared with recordings.

## Ideas for Later

* Add soundboard resonances to the hammer table, which now only spreads the strike out in time.
  That would use almost no extra CPU time, but some notes could become louder than their neighbors.
* Find out why voices use more CPU time in a `PolyphonicInstrument`. That could help every instrument.
* Give each preset its own soundboard. That would use about 225 KB for each one.
* Add an una corda pedal. For now, `Articulation.MUTE` plays more softly and with less brightness.
* Add `music.instruments.piano` to Syntona, after a new version of KSyn is published.
