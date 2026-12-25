# FocusSound

Zero-bloat, offline-first native Android ambient soundscape synthesizer, binaural beat generator, Pomodoro timer, and sleep fade-out app powered by real-time pure Kotlin procedural DSP—with zero bundled audio files, zero ads, and zero network permissions.

English | [简体中文](README.zh-CN.md)

![Android](https://img.shields.io/badge/Android-API%2026%E2%80%9336-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin + Compose](https://img.shields.io/badge/Kotlin%202.1-Jetpack%20Compose%20%2B%20M3-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Audio Assets](https://img.shields.io/badge/Bundled%20Audio-Zero%20(Procedural%20DSP)-0A84FF?style=flat-square)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

## Why FocusSound?

Mainstream focus and sleep sound apps (such as Tide or Sleep as Android add-on packs) bundle hundreds of megabytes of looping `.mp3`/`.wav` clips, gate basic soundscapes behind recurring subscriptions, and run background trackers. **FocusSound** replaces static loops with mathematically synthesized, non-repeating stereo audio generated live on-device at 44.1 kHz 16-bit PCM.

- **7 real-time procedural stereo DSP engines**: White, Pink, and Brown noise, Rain with stochastic resonant droplets, dual-LFO Ocean Waves, crackling Campfire, and phase-accurate Binaural Beats—all synthesized on a dedicated audio thread with zero bundled audio files.
- **Zero network permissions, zero ads, zero telemetry**: `AndroidManifest.xml` declares no `INTERNET` permission, `android:allowBackup="false"` disables cloud extraction, and custom presets/history stay in `MODE_PRIVATE` `SharedPreferences`.
- **Click-free multi-track mixer & soft limiter**: Independent per-track volume/mute with 15 ms exponential parameter slewing, sample-accurate cosine fade-in/fade-out envelopes, and a `tanh` soft-clipping limiter guaranteeing finite outputs strictly within `[-1.0, 1.0]`.
- **Pomodoro focus cycles & sleep fade-out**: Configurable Work / Short Break / Long Break cycles (`25/5`, `50/10`, `15/3`, `90/15`), cosine ease-out sleep attenuation with automatic `AudioTrack` shutdown, and local 7-day focus stats and streaks.
- **Rock-solid Android background playback**: Foreground `mediaPlayback` service (`AmbientPlaybackService`) with `AudioFocusRequest` handling (smooth 0.25x ducking, transient pause/resume, `ACTION_AUDIO_BECOMING_NOISY` pause), framework `MediaSession` + `MediaStyle` notification, Quick Settings tile, and a bounded `PARTIAL_WAKE_LOCK` held exclusively during active sleep fade-out.
- **Pure Kotlin/JVM `:core-dsp` architecture**: All synthesis, mixing, timer state machines, and RFC 8259 JSON serialization live in `:core-dsp` with zero Android framework dependencies for fast, deterministic JVM unit tests.

## System Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/focussound-architecture.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/focussound-architecture.light.png">
  <img alt="FocusSound System Architecture" src="docs/architecture/focussound-architecture.light.png">
</picture>

Interactive & vector views: [Interactive HTML](docs/architecture/focussound-architecture.html) · [Light SVG](docs/architecture/focussound-architecture.light.svg) · [Dark SVG](docs/architecture/focussound-architecture.dark.svg)

**At a Glance:**
- **Pure Kotlin/JVM Engine (`:core-dsp`)**: `ProceduralSoundEngine`, `SoundscapeMixer`, `FocusTimerEngine`, and `ScenePresetStore` have zero Android SDK dependencies, enabling deterministic `SplitMix64`-seeded DSP and timer verification via `./gradlew :core-dsp:test`.
- **Process-Scoped Runtime (`:app`)**: `FocusSoundRuntime` hosts a single `FocusSoundController` shared by Jetpack Compose (`FocusSoundViewModel`), `AmbientPlaybackService`, and `FocusSoundTileService` so playback and timer state stay synchronized across Activity recreation and screen locks.
- **Isolated Real-Time Audio Pipeline**: `AmbientAudioPlayer` runs a dedicated `THREAD_PRIORITY_AUDIO` daemon thread pulling 1024-frame stereo PCM-16 buffers (~23.2 ms) from `SoundscapeMixer` into `AndroidAudioTrackSink` (`MODE_STREAM`), decoupled via `PcmAudioSink` for headless JVM testing.

## Core Workflow

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/focussound-workflow.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/focussound-workflow.light.png">
  <img alt="FocusSound Core Workflow" src="docs/architecture/focussound-workflow.light.png">
</picture>

Interactive & vector views: [Interactive HTML](docs/architecture/focussound-workflow.html) · [Light SVG](docs/architecture/focussound-workflow.light.svg) · [Dark SVG](docs/architecture/focussound-workflow.dark.svg)

1. **Select & Start**: Pick a built-in or custom preset, dial per-track levels in the Mixer, or arm a Pomodoro / Sleep countdown from Compose UI, the Quick Settings tile (`FocusSoundTileService`), or lock-screen `MediaSession` controls.
2. **Promote Foreground Service & Acquire AudioFocus**: `AmbientPlaybackService` immediately promotes to a `mediaPlayback` foreground service (satisfying Android API 26+ 5-second FGS rules) and requests `AUDIOFOCUS_GAIN` via `AudioFocusController`.
3. **Synthesize, Mix & Soft-Limit Live**: On `FocusSound-AudioThread`, `ProceduralSoundEngine` synthesizes active stereo channels, `SoundscapeMixer` applies 15 ms gain slewing, cosine fade/sleep/ducking multipliers, and `tanh` soft-clipping limiting, then interleaves 16-bit PCM into a preallocated 1024-frame buffer.
4. **Stream PCM-16 & Guard Interruptions**: `AndroidAudioTrackSink` performs blocking 44.1 kHz stereo writes while `AudioFocusController` smoothly ducks to `0.25x` on `LOSS_TRANSIENT_CAN_DUCK`, pauses on transient loss or headphone disconnect (`ACTION_AUDIO_BECOMING_NOISY`), and resumes on `AUDIOFOCUS_GAIN`.
5. **Sleep Fade-Out, Record & Clean Teardown**: During the sleep fade window, `TimedWakeLockManager` holds a bounded `PARTIAL_WAKE_LOCK` (10 s–65 min cap) so Android Doze never freezes the cosine ramp. When countdown hits zero, `AudioTrack` stops, completed Pomodoro sessions persist as JSON in `MODE_PRIVATE` `SharedPreferences`, and the service releases AudioFocus, WakeLock, and notification cleanly.

## Key Capabilities

### Procedural Stereo DSP Generators (`:core-dsp`)

All noise generators use a deterministic, zero-allocation 64-bit `SplitMix64` PRNG (`DeterministicPrng`) with distinct left/right seeds for wide, decorrelated stereo imaging.

| Channel | Generator Class | Synthesis Algorithm & Acoustic Character |
| --- | --- | --- |
| **White Noise** | `WhiteNoiseGenerator` | Decorrelated stereo uniform broadband masking (`[-1, 1]` scaled by `0.35`), lag-1 autocorrelation near `0.0`. |
| **Pink Noise** | `PinkNoiseGenerator` | Paul Kellet refined 7-stage IIR filter (`b0..b6`) per channel approximating `-3 dB/octave` (`1/f`) spectral density. |
| **Brown / Red Noise** | `BrownNoiseGenerator` | Leaky integrator (`0.992 * y[n-1] + step * x[n]`) + one-pole DC-blocking HPF (`alpha = 0.9985`) for `-6 dB/octave` (`1/f²`) warmth. |
| **Rain** | `RainGenerator` | Band-shaped pink noise rainfall bed (350 Hz HPF → 4800 Hz LPF) + 8-voice Poisson stochastic droplet pool (`~18/sec`, resonant pings 1.1–4.5 kHz, stereo panned). |
| **Ocean Waves** | `OceanWavesGenerator` | Dual slow LFOs (`0.11 Hz` wave + `0.043 Hz` swell, `0.35 rad` stereo shoreline lag) modulating amplitude and dynamic LPF cutoff (`220–2200 Hz`) over layered pink/brown surf. |
| **Campfire** | `CampfireGenerator` | Low-passed brown ember rumble (`~160 Hz` with `0.7 Hz` flicker) + 6-voice transient pool (`~11/sec`) blending high-passed spark crackles and damped wood pops (`650 Hz–5.4 kHz`). |
| **Binaural Beats** | `BinauralBeatsGenerator` | Double-precision `2π`-wrapped stereo sine phase accumulators (`carrierHz` `60..800 Hz`, `beatHz` `0.5..60 Hz`) with click-free 25 ms exponential frequency slewing. |

### Built-in Binaural Profiles & Scene Presets

| Binaural Profile | Left / Right Carrier | Beat Frequency | Target State |
| --- | --- | --- | --- |
| **40Hz Focus** | `200 Hz` / `240 Hz` | `40 Hz` (Gamma) | Deep focus & cognitive clarity |
| **10Hz Calm** | `200 Hz` / `210 Hz` | `10 Hz` (Alpha) | Relaxed alertness |
| **6Hz Sleep** | `200 Hz` / `206 Hz` | `6 Hz` (Theta) | Wind-down & sleep onset |
| **2Hz Deep Sleep** | `180 Hz` / `182 Hz` | `2 Hz` (Delta) | Deep restorative sleep |

- **Built-in Presets (`ScenePresetStore`)**: **Deep Code** (Brown Noise + Rain + 40 Hz Gamma), **Rainy Cabin** (Rain + Campfire + Brown Noise), **Ocean Night** (Ocean Waves + Pink Noise + 6 Hz Theta), and **40Hz Flow** (Pink Noise + 40 Hz Gamma), plus unlimited custom mixes persisted via a zero-dependency RFC 8259 JSON codec.
- **Multi-Track Mixer & Limiter (`SoundscapeMixer`)**: Per-track gain & mute, master volume, sleep fade multiplier, and AudioFocus ducking multiplier—all smoothed via 15 ms exponential slewing (`FadeEnvelope` cosine ramps + `tanh` soft-clipping limiter with explicit `isFinite()` sanitization).
- **Pomodoro Focus, Sleep Fade & Stats (`FocusTimerEngine`)**: Configurable cycles (`25/5`, `50/10`, `15/3`, `90/15`), pause/resume/skip/reset, circular progress ring, sleep countdown (`1–240 min`, fade window `5–3600 s`), and local analytics (today's focus minutes, total minutes, completed Pomodoros, UTC consecutive-day streak, 7-day bar chart, and session history).

## Quick Start

### Prerequisites

- **OpenJDK 17+**
- **Android SDK** (`compileSdk = 36`, `minSdk = 26`, `targetSdk = 36`)
- Set `ANDROID_HOME` to your Android SDK path if it differs from the default (`Makefile` defaults to `$(HOME)/Library/Android/sdk` on macOS; override with `ANDROID_HOME=/path/to/android-sdk`).

### Build & Test Commands

```bash
# Run all :core-dsp JVM tests and :app debug unit tests
make test

# Assemble Debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# Run all unit tests and assemble Debug APK
make check

# Clean all Gradle build outputs
make clean
```

Equivalent Gradle wrapper commands:

```bash
./gradlew :core-dsp:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

### Android Permissions & System Integration Notes

FocusSound follows strict least-privilege permissions—**no `INTERNET`, Storage, Camera, Microphone, Location, VpnService, NotificationListener, or Shizuku permissions are requested**:

| Permission / Component | Purpose & Scope |
| --- | --- |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Keeps `AmbientPlaybackService` (`android:exported="false"`) alive during screen-off ambient playback and countdowns on Android 14+. |
| `POST_NOTIFICATIONS` | Optional runtime permission on Android 13+ (API 33+) to display the `MediaStyle` playback control notification; audio synthesis still works if denied. |
| `WAKE_LOCK` | Used exclusively by `TimedWakeLockManager` for a bounded non-reference-counted `PARTIAL_WAKE_LOCK` (10 s–65 min cap) during active sleep fade-out, always released on pause, stop, completion, or service teardown. |
| `BIND_QUICK_SETTINGS_TILE` | Protects `FocusSoundTileService` so only Android System UI can bind and toggle playback from the Quick Settings shade. |

## Project Structure

```text
openFocussound/
├── core-dsp/                               # Pure Kotlin/JVM library (JDK 17, zero Android deps)
│   ├── build.gradle.kts
│   └── src/
│       ├── main/kotlin/io/focussound/dsp/
│       │   ├── ProceduralSoundEngine.kt    # SplitMix64 PRNG + 7 stereo DSP generators
│       │   ├── SoundscapeMixer.kt          # Multi-track mixer, 15 ms slew, FadeEnvelope, tanh limiter
│       │   ├── FocusTimerEngine.kt         # Pomodoro/Sleep state machine & 7-day analytics
│       │   └── ScenePresetStore.kt         # Built-in/custom presets + RFC 8259 JSON codec
│       └── test/kotlin/io/focussound/dsp/  # Deterministic JUnit 4 DSP, mixer, timer & preset tests
├── app/                                    # Native Android app (Compose + Material 3, API 26–36)
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml         # Zero INTERNET; mediaPlayback FGS + QS Tile
│       │   ├── java/io/focussound/app/
│       │   │   ├── MainActivity.kt         # Edge-to-edge Compose host & 4-tab NavigationBar
│       │   │   ├── FocusSoundRuntime.kt    # Process-scoped singleton bridging UI, FGS & Tile
│       │   │   ├── FocusSoundViewModel.kt  # FocusSoundController, PlaybackServiceBridge & StateFlow
│       │   │   ├── audio/                  # AmbientAudioPlayer, PcmAudioSink, AndroidAudioTrackSink
│       │   │   ├── data/                   # FocusPersistence, SharedPrefsFocusPersistence
│       │   │   ├── service/                # AmbientPlaybackService, AudioFocusController,
│       │   │   │                           # TimedWakeLockManager, FocusSoundTileService,
│       │   │   │                           # PlaybackNotificationModel
│       │   │   └── ui/                     # FocusScreen, MixerScreen, SleepScreen, StatsScreen, Theme
│       │   └── res/                        # Vector icons, strings, backup/data-extraction exclusions
│       └── test/java/io/focussound/app/    # Controller, AudioFocus, Notification/Tile & WakeLock tests
├── docs/
│   ├── SPEC.md                             # Detailed DSP equations, threading & state specification
│   └── architecture/                       # Archify interactive HTML, SVG & PNG diagrams
├── .github/
│   ├── ISSUE_TEMPLATE/                     # Bug report, feature request & issue config
│   └── PULL_REQUEST_TEMPLATE.md
├── CONTRIBUTING.md
├── SECURITY.md
├── Makefile
├── settings.gradle.kts
└── LICENSE
```

## Documentation, Contributing & Security

- **Technical Specification**: [docs/SPEC.md](docs/SPEC.md)
- **Contributing Guide**: [CONTRIBUTING.md](CONTRIBUTING.md)
- **Security & Privacy Policy**: [SECURITY.md](SECURITY.md)
- **License**: MIT License — see [LICENSE](LICENSE)
