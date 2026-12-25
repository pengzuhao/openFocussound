## Summary

<!-- Explain what this PR changes and why. Link related issues (e.g., Closes #12). -->

## Scope of Changes

- [ ] `:core-dsp` (Procedural DSP Generators / Mixer / Timer Engine / Preset Store)
- [ ] `:app` Audio & Service (`AmbientAudioPlayer` / `AmbientPlaybackService` / `AudioFocusController` / `TimedWakeLockManager` / `FocusSoundTileService`)
- [ ] `:app` Jetpack Compose UI (`FocusScreen` / `MixerScreen` / `SleepScreen` / `StatsScreen`)
- [ ] Documentation / Tests / Build Tooling

## Verification

<!-- Describe how you verified the change locally. -->

- [ ] `make test` passes (`:core-dsp:test` and `:app:testDebugUnitTest`)
- [ ] `make build` assembles `app-debug.apk` cleanly
- [ ] Added or updated deterministic unit tests covering normal and edge/error cases
- [ ] Verified playback, AudioFocus, notification controls, or Compose UI on a device/emulator (if `:app` runtime or UI changed)

## Checklist

- [ ] `:core-dsp` keeps zero Android framework imports and zero external runtime dependencies
- [ ] Real-time DSP path avoids per-frame allocations and keeps output finite in `[-1.0, 1.0]`
- [ ] Offline-first, zero-assets, zero-ads, and zero-`INTERNET`-permission principles preserved
- [ ] Updated `docs/SPEC.md` and `README.md` / `README.zh-CN.md` if public behavior, DSP models, or permissions changed
