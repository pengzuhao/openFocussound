# FocusSound Technical Specification

## 1. Overview

FocusSound is a native Android procedural ambient soundscape, binaural beat generator, Pomodoro focus timer, and sleep fade-out application built with Kotlin, Jetpack Compose, and Material 3. All audio is generated mathematically on-device in real time at 44.1 kHz stereo 16-bit PCM with zero bundled audio files and zero network access.

## 2. Module Architecture

| Module | Plugin / Runtime | Responsibilities |
| :--- | :--- | :--- |
| `:core-dsp` | `org.jetbrains.kotlin.jvm` (JDK 17) | Deterministic PRNG, 7 stereo procedural DSP generators, multi-track mixer, `tanh` soft limiter, fade envelopes, PCM-16 conversion, Pomodoro/Sleep timer state machine, preset store, and zero-dependency JSON codec. |
| `:app` | `com.android.application` (AGP 8.13.0, compileSdk 36, minSdk 26) | `AudioTrack` streaming playback thread (`AmbientAudioPlayer`), `SharedPreferences` persistence, `FocusSoundController` / `FocusSoundViewModel`, and 4 Material 3 Compose screens (`Focus`, `Mixer`, `Sleep`, `Stats`). |

## 3. Procedural DSP Specification (`ProceduralSoundEngine.kt`)

All noise-based generators use a deterministic, zero-allocation 64-bit SplitMix64 PRNG (`DeterministicPrng`) with distinct channel seeds for decorrelated stereo width. Calling `reset()` reproduces bit-identical output for deterministic testing.

1. **White Noise (`WhiteNoiseGenerator`)**:
   - Independent left/right uniform samples in `[-1, 1]` scaled by `0.35`.
   - Expected lag-1 autocorrelation near `0.0`.
2. **Pink Noise (`PinkNoiseGenerator`)**:
   - Paul Kellet's refined 7-stage IIR filter (`b0..b6`) per stereo channel approximating `-3 dB/octave` (`1/f`) power spectral density.
3. **Brown / Red Noise (`BrownNoiseGenerator`)**:
   - Leaky integrator `y[n] = 0.992 * y[n-1] + step * x[n]` followed by a one-pole DC-blocking high-pass filter (`alpha = 0.9985`) to prevent sub-audible drift while preserving `-6 dB/octave` warmth and high lag-1 autocorrelation (`> 0.90`).
4. **Rain (`RainGenerator`)**:
   - Steady rain bed: pink noise passed through a 350 Hz high-pass and 4800 Hz low-pass cascade.
   - Stochastic droplets: 8-voice pool triggered via Poisson probability (`~18 droplets/sec`), each synthesized as an exponentially decaying resonant sine ping (`1.1 kHz–4.5 kHz`, decay `12–48 ms`) with equal-power stereo panning.
5. **Ocean Waves (`OceanWavesGenerator`)**:
   - Dual slow LFOs (`0.11 Hz` wave cycle + `0.043 Hz` tide swell) with `0.35 rad` stereo phase lag.
   - Modulates both amplitude and dynamic one-pole LPF cutoff (`220 Hz` receding trough to `2200 Hz` foaming crest) over layered pink surf and brown undertow noise.
6. **Campfire (`CampfireGenerator`)**:
   - Hearth rumble: brown noise low-passed at `~160 Hz` with subtle `0.7 Hz` flame flicker modulation.
   - Crackles & wood pops: 6-voice transient pool (`~11 events/sec`) blending high-passed spark noise with damped resonant wood pop tones (`650 Hz–5.4 kHz`, decay `1.5–22 ms`).
7. **Binaural Beats (`BinauralBeatsGenerator`)**:
   - Double-precision phase accumulators wrapped modulo `2π`: Left oscillates at `carrierHz` (clamped `60..800 Hz`), Right oscillates at `carrierHz + beatHz` (`beatHz` clamped `0.5..60 Hz`).
   - Built-in profiles: `40Hz Focus` (`200/240 Hz`), `10Hz Calm` (`200/210 Hz`), `6Hz Sleep` (`200/206 Hz`), `2Hz Deep Sleep` (`180/182 Hz`).
   - Exponential 25 ms frequency slewing prevents audible clicks during live preset changes.

## 4. Multi-Track Mixer & Limiter (`SoundscapeMixer.kt`)

- **Parameter Smoothing**: Per-track gain, master volume, and sleep gain multiplier use one-pole exponential smoothing (`tau = 15 ms`) to eliminate zipper noise during slider drags.
- **Fade Envelope (`FadeEnvelope`)**: Sample-accurate linear or cosine (`0.5 - 0.5 * cos(pi * t)`) fade-in/fade-out gain curve applied per audio frame.
- **Soft Limiter**: Every output sample passes through `softLimit(x, drive) = tanh(x * drive)` with explicit `isFinite()` sanitization (`NaN`/`Infinity` -> `0f`) and clamping to `[-1.0f, 1.0f]`.
- **PCM-16 Conversion**: Interleaves stereo float pairs into `ShortArray` (`[L0, R0, L1, R1, ...]`) scaled by `32767.0f` and clamped to `Short.MIN_VALUE..Short.MAX_VALUE`.

## 5. Audio Threading Model (`AmbientAudioPlayer.kt`)

- Uses Android `AudioTrack` in `MODE_STREAM` with `USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `ENCODING_PCM_16BIT`, `CHANNEL_OUT_STEREO`, and `44,100 Hz`.
- Dedicated daemon thread (`FocusSound-AudioThread`) raises priority via `Process.THREAD_PRIORITY_AUDIO`, renders 1024-frame buffers (~23.2 ms) using preallocated scratch arrays, and performs blocking writes.
- `stop()` atomically clears the running flag, joins the audio thread (1.5 s timeout), flushes/stops/releases the `AudioTrack`, and resets playback and peak-meter flows.
- `PcmAudioSink` interface decouples hardware `AudioTrack` from streaming loop verification in JVM unit tests.

## 6. Focus Timer, Sleep Fade & Presets (`FocusTimerEngine.kt`, `ScenePresetStore.kt`)

- **Pomodoro Cycle**: `WORK` transitions to `SHORT_BREAK` for cycles `1..(N-1)` and `LONG_BREAK` on cycle `N` (resetting cycle counter), then returns to `WORK`. Completed `WORK` sessions are recorded with timestamps and active preset names.
- **Sleep Countdown**: Maintains `sleepFadeGain = 1.0` until `remainingSeconds < fadeOutSeconds`, then evaluates cosine ease-out `0.5 * (1 - cos(pi * remaining / fadeOutSeconds))` down to `0.0`. Reaching `0` emits `TimerEvent.SleepCompletedAutoStop`, triggering `AmbientAudioPlayer.stop()`.
- **Analytics**: Aggregates today's focus minutes, total minutes, completed Pomodoros, 7-day daily totals, and UTC consecutive-day streak.
- **Persistence**: `ScenePresetStore` ships 4 built-in presets (`Deep Code`, `Rainy Cabin`, `Ocean Night`, `40Hz Flow`) and provides a self-contained RFC 8259 JSON serializer/parser for custom presets and session history stored in `SharedPreferences`.
