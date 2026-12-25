# Contributing to FocusSound

Thank you for your interest in contributing to **FocusSound**! FocusSound is an open-source (MIT), offline-first, ad-free native Android ambient soundscape synthesizer, binaural beat generator, and Pomodoro/sleep timer built with **Kotlin + Jetpack Compose + Material 3 + procedural `AudioTrack` DSP** (`compileSdk = 36`, `minSdk = 26`).

## Prerequisites

- **OpenJDK 17+**
- **Android SDK** with Platform `36` (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`)
- `ANDROID_HOME` configured (or passed inline when invoking `make`)
- Familiarity with Kotlin coroutines/StateFlow, Jetpack Compose Material 3, and real-time audio / Android `AudioTrack` lifecycle basics

## Local Development Workflow

FocusSound splits pure domain/audio math from Android framework plumbing across two Gradle modules:

- `:core-dsp` — Pure Kotlin/JVM library (`org.jetbrains.kotlin.jvm`, zero Android SDK dependencies) containing `ProceduralSoundEngine`, `SoundscapeMixer`, `FocusTimerEngine`, and `ScenePresetStore`.
- `:app` — Android Jetpack Compose client, `AmbientAudioPlayer`, `AmbientPlaybackService`, `AudioFocusController`, `TimedWakeLockManager`, `FocusSoundTileService`, and `SharedPrefsFocusPersistence`.

```bash
# 1. Run all :core-dsp JVM tests and :app debug unit tests
make test

# 2. Assemble the Debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# 3. Run tests and assemble Debug APK in one command
make check

# 4. Clean Gradle build outputs
make clean
```

To override the Android SDK path or run a single module's test suite:

```bash
ANDROID_HOME=/path/to/android-sdk make check
./gradlew :core-dsp:test
./gradlew :app:testDebugUnitTest
```

## Architecture & Engineering Guidelines

1. **Keep `:core-dsp` Pure Kotlin/JVM**:
   - Never import `android.*` or `androidx.*` classes inside `core-dsp/`.
   - Keep external runtime dependencies in `:core-dsp` at **zero** (even JSON serialization in `ScenePresetStore` is self-contained RFC 8259 Kotlin).
   - Preserve deterministic `SplitMix64` PRNG behavior so `reset()` reproduces bit-identical stereo samples in unit tests.
2. **Real-Time DSP & Audio Thread Safety**:
   - Avoid per-frame heap allocations inside `ProceduralSoundEngine` and `SoundscapeMixer.renderPcm16Interleaved(...)`; reuse preallocated buffers on `FocusSound-AudioThread`.
   - Maintain numerical safety invariants: every output sample must be finite (`isFinite()` sanitization), soft-limited via `tanh`, and clamped strictly within `[-1.0f, 1.0f]` before PCM-16 conversion.
   - Smooth live parameter updates (15 ms exponential gain slewing, 25 ms binaural frequency slewing) so UI slider drags and preset switches never produce zipper noise or audible clicks.
3. **Offline-First, Zero-Assets & Zero-Ads Policy**:
   - Never add `android.permission.INTERNET`, analytics/telemetry SDKs, ads, paywalls, or bundled `.mp3`/`.wav`/`.ogg` audio files.
   - Keep `android:allowBackup="false"` and the backup/data-extraction exclusion rules intact.
4. **Keep Android Services Headless-Testable**:
   - Follow the existing interface seams (`PcmAudioSink`, `PlaybackServiceBridge`, `AudioFocusBackend`, `WakeLockHandle`, `FocusPersistence`) so state transitions in `FocusSoundController`, `AudioFocusController`, `PlaybackDisplayMapper`, and `TimedWakeLockManager` can be verified deterministically in `:app:testDebugUnitTest`.
   - Preserve the API 26+ `startForegroundService` 5-second promotion contract and bounded `PARTIAL_WAKE_LOCK` release guarantees (`try`/`finally`).
5. **No Personal Paths or Secrets**:
   - Never commit personal machine paths, local `local.properties` files, signing keystores, or credentials.

## Commit Message Convention

We follow [Conventional Commits](https://www.conventionalcommits.org/):

- `feat(dsp): add gentle wind harmonic modulation channel`
- `fix(mixer): guard non-finite gain inputs before tanh soft limiter`
- `fix(service): release timed WakeLock when AudioFocus is permanently lost`
- `test(timer): cover sleep fade cosine boundary at remainingSeconds == 0`
- `docs: update README architecture and permission table`

## Pull Request Checklist

Before opening a pull request, please verify:

- [ ] `make test` passes cleanly across both `:core-dsp:test` and `:app:testDebugUnitTest`.
- [ ] `make build` assembles `app-debug.apk` without errors.
- [ ] New or changed DSP, mixer, timer, or service state logic includes deterministic unit tests covering both normal and edge/failure paths (e.g., `NaN`/`Inf` guard, transient/permanent AudioFocus loss, noisy disconnect, malformed JSON, WakeLock timeout cap).
- [ ] `:core-dsp` remains 100% pure Kotlin/JVM with zero Android imports or third-party runtime dependencies.
- [ ] No `INTERNET` permission, bundled audio binaries, telemetry, or local machine paths were introduced.
- [ ] Updated `docs/SPEC.md` and `README.md` / `README.zh-CN.md` if public behavior, DSP equations, or permissions changed.
