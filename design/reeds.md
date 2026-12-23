# Reed Instruments

Physical models of a clarinet, oboe, bassoon and saxophone.

## Goals

1. Low CPU load, which matters more than realism.
2. Sound more like a reed than like a violin.
3. Support the articulations in the MIDI 2.0 Orchestral Articulation Profile.

## Structure

* `ReedPipe` - unit generator with the reed and the bore
* `ReedPlayerControl` - vibrato, flutter tongue, growl, tongue noise and loudness
* `ReedVoice` - a `ReedPipe` with envelopes, articulations and presets
* `ReedInstrument` - one `ReedVoice` followed by a `ModalBody` for the fixed formants

A reed instrument has a single voice. A new note takes over from the old one.
A late note off for the old note is ignored.

## Model of the Reed

The reed is a valve that is controlled by pressure. When the pressure in the mouth is much higher than
the pressure in the bore, the reed bends and closes the gap.
A pulse of pressure travels down the bore, reflects from the open end, and returns to push the reed open or shut.

    difference = breath - borePressure
    reflection = clamp((1 - stiffness) + (stiffness * difference), -1, +1)
    intoBore = breath - (difference * reflection)

The reflection is 1.0 when the reed is shut. The clamp makes the harmonics. No lookup table is needed.

A double reed is stiffer than a single reed, but it closes the same way, so one model is used for both.

## Model of the Bore

The shape of the bore matters more than the number of reeds.

| Instrument | Bore | Harmonics |
|---|---|---|
| Clarinet | cylinder | odd, hollow |
| Saxophone, oboe, bassoon | cone | all |

A cone that is driven by a reed behaves like a string that is driven partway along its length.
So `ReedPipe` has two delay lines like `BowedString`, with a reed instead of a bow.
The position of the reed in the loop sets the shape.

* 0.50 is a cylinder. The even harmonics cancel.
* 0.31 is a cone.
* Below about 0.30 the pipe tends to jump up an octave. The `Conicity` port cannot reach that range.

## Problems That Were Solved

### DC in the Loop

The steady flow of breath adds a small DC offset on every trip around the loop.
The loop only loses 2% per trip, so the DC builds up to about 50 times the amount added.
An early version hit the safety limit and high notes on the oboe went silent.
The DC is now tracked by a very low filter and subtracted inside the loop.
The filter changes the phase, so the length of the delay is corrected to stay in tune.

The DC drains more quickly when the player is not blowing.
Otherwise a low note would keep using the CPU for several seconds after it could no longer be heard.

### Starting in the Right Register

A weak vibration in a cone can grow faster at the octave than at the fundamental.
So when the breath rises above the pressure needed to play:

* A few cycles of a windowed sine wave at the fundamental are added to the breath.
* The bore starts dark, which favors the fundamental. It opens up when the vibration becomes strong.

A pulse stronger than about 0.5 brings the octave jumps back. A weaker or shorter one is slower to speak.

Measured with several thousand notes over a range of pitch, breath pressure and attack time:

| Preset | Octave jumps | Average time to speak | Lowest notes |
|---|---|---|---|
| Oboe | 2 of 1480, both with a very sudden breath | 40 msec | 64 msec |
| Bassoon | 0 of 1720 | 91 msec | 183 msec |
| Saxophone | 0 of 2200 | 81 msec | 189 msec |

Slurs of up to two octaves down, and a twelfth up, all landed on the right note.

### Tonguing Repeated Notes

At first about 2% of the notes that were tongued soon after another note jumped up an octave,
and up to 10% on the oboe. There were two causes.

* The previous note was still ringing in the bore. Now the bore is faded out when the breath stops.
* The breath came back too suddenly after the tongue. Now it returns at the attack rate of the note.

That reduced the jumps from 455 to 3 in a test of 24360 notes. All three were on the oboe.

### Clicks Between Close Notes

A tongued note that started within about 30 msec of the previous one made a click. There were two causes.

* The pitch changed while the previous note was still ringing, which suddenly changed the length of the bore.
  Now the pipe keeps its old tuning until the previous note has been damped and cleared.
* After it was cleared, the bore opened at full strength when the breath was already flowing. Now it fades in.

## Playing a Note

* The reed is silent when the breath is below about 0.5. The amplitude of a note is mapped to a breath of 0.62 to 0.90.
* That only changes the loudness by about 4 dB, so a second envelope controls the loudness of the output.
* The tongue makes a puff of noise. It also stops the breath for a moment if the previous note is still sounding.
* `LEGATO` only changes the pitch, if the previous note is still held. Otherwise the note is tongued.
* `ReedInstrument` is a `MonophonicInstrument`. It sounds as long as any note is held.
  Releasing a note slurs back to the most recent note that is still held, so trills work.
* Vibrato starts after a delay. It mostly changes the pitch, and slightly changes the breath.
* All decisions about a note are made in a command that runs at the time of the note.
  They depend on whether another note is held at that time.
  Also a voice that was enabled early would be silent, and would disable itself before the note started.

### Articulations

| Articulation | On a reed |
|---|---|
| `NORMAL`, `TENUTO`, `MARCATO`, `STACCATO`, `STACCATISSIMO`, `SON_FILE` | different envelopes for the breath and loudness |
| `MUTE` | soft, dark subtone |
| `PIZZICATO` | played as `STACCATO`, which is the fallback in the MIDI profile |
| `LEGATO` | new pitch without using the tongue |
| `TREMOLO` | flutter tongue, breath modulated at 25 Hz |
| `GROWL` | breath modulated at 90 Hz, with more noise |
| `SNAP` | slap tongue, loud puff with very little breath |
| `SCOOP` | starts 2 semitones low and slides up |
| `FALL`, `DOIT` | slides down or up after the note off |

The MIDI profile does not have a tenuto, and it treats a mute as a controller.
So `TENUTO` and `MUTE` are sent as `NORMAL` and cannot be received.

## Performance

Milliseconds of CPU time to synthesize one minute of audio, on a Mac desktop JVM.

| | Playing | Silent |
|---|---|---|
| `ReedInstrument` | 675 | 355 |
| `BowedStringInstrument` with one string | 870 | 594 |

`ReedPlayerControl` replaced about ten simple units, which reduced the time for a `ReedVoice` from 390 to 240.
Most of the remaining time is in the `ModalBody` and in the units that export the ports of the voice.
