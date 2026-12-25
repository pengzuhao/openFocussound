# Security Policy

## Security & Privacy Model

**FocusSound** is engineered as a **100% offline-first, ad-free, zero-telemetry, zero-network** Android application. Every ambient soundscape is synthesized mathematically on-device in pure Kotlin; no remote servers, analytics SDKs, or cloud accounts exist.

### Android Permission & Component Boundaries

FocusSound declares only the minimum permissions required for reliable screen-off media playback and sleep fade-out:

| Permission / Component | Manifest Configuration | Security Boundary & Enforcement |
| --- | --- | --- |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | `AmbientPlaybackService` (`android:exported="false"`, `foregroundServiceType="mediaPlayback"`) | Service is strictly private to the app (`exported="false"`), preventing third-party apps from spoofing playback intents. All notification `PendingIntent`s use `PendingIntent.FLAG_IMMUTABLE`. |
| `POST_NOTIFICATIONS` | Optional runtime request on Android 13+ (API 33+) | Checked via `ContextCompat.checkSelfPermission` before `notificationManager.notify(...)`. Playback and timers continue gracefully if denied. |
| `WAKE_LOCK` | `TimedWakeLockManager` + `AndroidPartialWakeLockHandle` | Non-reference-counted `PARTIAL_WAKE_LOCK` (`FocusSound:SleepFadeWakeLock`) is acquired **only** during an active sleep fade-out window, strictly bounded to `10 s..65 min` (`WakeLockPolicy`), and always released inside `finally` blocks on pause, stop, fade completion, or service teardown. |
| `BIND_QUICK_SETTINGS_TILE` | `FocusSoundTileService` (`android:exported="true"`) | Protected by `android.permission.BIND_QUICK_SETTINGS_TILE` so only Android System UI can bind the tile service. |
| `ACTION_AUDIO_BECOMING_NOISY` | Dynamic `BroadcastReceiver` in `AmbientPlaybackService` | Registered with `ContextCompat.RECEIVER_NOT_EXPORTED` only while actively playing and unregistered on pause, permanent focus loss, or teardown. |

**Explicitly Not Requested**: FocusSound does **not** declare or use `INTERNET`, `ACCESS_NETWORK_STATE`, External Storage (`READ_MEDIA_*` / `MANAGE_EXTERNAL_STORAGE`), `CAMERA`, `RECORD_AUDIO`, Location, `VpnService`, `NotificationListenerService`, `AccessibilityService`, or `Shizuku`.

### Local Storage & Input Hardening

- **Private Offline Persistence**: Custom presets and Pomodoro session history are stored in `SharedPreferences` (`focussound_prefs`) using `Context.MODE_PRIVATE`.
- **Backup & Extraction Disabled**: `AndroidManifest.xml` sets `android:allowBackup="false"`, and both `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` explicitly exclude `sharedpref` and `file` domains from cloud backups and device-to-device transfers.
- **Zero-Dependency JSON Parser**: `ScenePresetStore` implements a bounded, self-contained RFC 8259 JSON parser/serializer wrapped in `runCatching` (falling back safely to an empty list on corrupt payloads) and clamps all restored numeric parameters (`volume` in `0..1`, `binauralCarrierHz` in `60..800`, `binauralBeatHz` in `0.5..60`).
- **Audio Output Safety (Acoustic & Numerical Protection)**: `SoundscapeMixer` sanitizes non-finite float values (`NaN`/`Infinity` → `0f`), applies `tanh` soft-clipping limiting, and clamps samples strictly within `[-1.0f, 1.0f]` before scaling to 16-bit PCM, preventing numeric instability or sudden full-scale clipping spikes.

### Known Caveats & Scope Limitations

- **Unencrypted `SharedPreferences` at App Layer**: `focussound_prefs` stores custom preset names, channel gain values, and Pomodoro session timestamps as plaintext JSON inside the Android app sandbox, relying on Android's OS sandbox and File-Based Encryption rather than a separate app-layer Keystore cipher. Do not enter sensitive personal secrets into custom preset names or descriptions.
- **Exported Quick Settings Tile**: `FocusSoundTileService` must be `android:exported="true"` per the Android `TileService` contract; access is restricted by the system-level `android.permission.BIND_QUICK_SETTINGS_TILE` permission.
- **Release Minification**: `app/build.gradle.kts` currently sets `isMinifyEnabled = false` in the `release` build type for straightforward open-source auditing and reproducible debugging; downstream distributors may enable R8/ProGuard rules as needed.

## Supported Versions

Security fixes are applied to the latest commit on the default branch (`main`).

| Version | Supported |
| --- | --- |
| `main` (latest) | Yes |
| Older commits | No |

## Reporting a Vulnerability

If you discover a security, privacy, or stability vulnerability (such as an intent/component exposure, JSON parser DoS, WakeLock leak, or unsafe audio output spike):

1. **Please do not open a public GitHub issue** for unpatched vulnerabilities.
2. Report it privately using **GitHub Private Vulnerability Reporting** (**Security → Advisories → Report a vulnerability** on this repository), or contact the repository maintainer privately via GitHub.
3. Include the affected module/file (e.g., `AmbientPlaybackService.kt`, `ScenePresetStore.kt`, `SoundscapeMixer.kt`), Android API level, minimal reproduction steps or payload, and expected vs. actual behavior.

We aim to acknowledge reports within **5 business days** and coordinate remediation and disclosure with the reporter.
