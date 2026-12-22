# FocusSound

**FocusSound** is a 100% open-source (MIT), ad-free, offline-first native Android application (Kotlin + Jetpack Compose + Material 3) designed as a zero-bloat replacement for Tide (潮汐) and Sleep as Android ambient soundscapes.

Every sound in FocusSound is synthesized live in real time on a dedicated audio thread using pure Kotlin procedural DSP—requiring **zero bundled `.mp3`/`.wav` audio assets**, zero network permissions, zero telemetry, and zero subscriptions.

## Features

- **7 Procedural Stereo DSP Generators (`:core-dsp`)**
  - **White Noise**: Decorrelated stereo broadband masking via SplitMix64 PRNG.
  - **Pink Noise**: Paul Kellet 7-stage IIR `-3 dB/octave` (`1/f`) pinking filter bank.
  - **Brown / Red Noise**: Leaky integrator `-6 dB/octave` (`1/f²`) warmth with DC-blocking safety filter.
  - **Rain**: Band-shaped pink noise rainfall bed layered with stochastic resonant droplet impulses panned across the stereo field.
  - **Ocean Waves**: Dual slow LFOs modulating both amplitude and one-pole low-pass cutoff with stereo shoreline lag.
  - **Campfire**: Warm low-pass brown ember rumble with sparse high-passed transient crackles and resonant wood pops.
  - **Binaural Beats**: Exact phase-accumulating stereo sine oscillators (`200Hz/240Hz` for 40Hz Gamma Focus, `200Hz/210Hz` for 10Hz Alpha Calm, `200Hz/206Hz` for 6Hz Theta Sleep, `180Hz/182Hz` for 2Hz Delta Deep Sleep) with click-free frequency slewing.
- **Multi-Track Mixer & Soft-Clipping Limiter**
  - Independent per-track volume & mute, smooth parameter slewing (no slider zipper noise), sample-accurate cosine fade-in/fade-out envelopes, `tanh` soft-clipping limiter guaranteeing outputs strictly within `[-1.0, 1.0]` with zero `NaN`/`Inf`, and direct interleaved stereo 16-bit PCM output for Android `AudioTrack`.
- **Pomodoro Focus & Sleep Fade-Out Engine**
  - Configurable Work / Short Break / Long Break Pomodoro cycles (`25/5`, `50/10`, `15/3`, `90/15`), pause/resume/skip/reset, and live circular progress ring.
  - Sleep countdown timer with smooth cosine ease-out attenuation curve and automatic `AudioTrack` shutdown on completion.
  - Local focus statistics (daily focus minutes, completed Pomodoros, consecutive-day streak, 7-day bar chart, and session history).
- **Built-in & Custom Presets**
  - Ships with **Deep Code**, **Rainy Cabin**, **Ocean Night**, and **40Hz Flow**, plus custom mix saving and JSON persistence.

## Project Structure

- `core-dsp/` — Pure Kotlin/JVM DSP library (`ProceduralSoundEngine`, `SoundscapeMixer`, `FocusTimerEngine`, `ScenePresetStore`) + comprehensive JUnit tests.
- `app/` — Native Android Jetpack Compose + Material 3 app (`AmbientAudioPlayer`, `FocusSoundViewModel`, Focus/Mixer/Sleep/Stats screens) + JVM unit tests.
- `docs/SPEC.md` — Technical architecture, DSP equations, mixer/limiter invariants, and audio threading specification.

## Build & Test

Requirements:
- OpenJDK 17
- Android SDK (`compileSdk = 36`, `minSdk = 26`, `targetSdk = 36`)

```bash
# Run all :core-dsp and :app unit tests
make test

# Assemble Debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# Run tests and assemble Debug APK
make check

# Clean build outputs
make clean
```

`Makefile` defaults `ANDROID_HOME` to `$(HOME)/Library/Android/sdk` (override with `ANDROID_HOME=/path/to/sdk make test build`).

## License

MIT License — see [LICENSE](LICENSE).
