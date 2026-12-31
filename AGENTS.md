# AGENTS.md — hermes-gadget-wearos

Wear OS client for the Hermes gadget plugin: pixel-art device face, 5×7 bitmap
font, full-screen hold-to-talk voice, pairing-code flow.

**Repo class: Public.** Kotlin/Gradle Wear OS app, package `dev.hermesgadget`,
version `0.5.0`.

## Commands

```bash
./gradlew testDebugUnitTest assembleDebug
# APK -> app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17+ (JDK 21 recommended), Android SDK Platform 34, Gradle wrapper
8.7 (committed). Watch side requires Wear OS 4+ (Android 13+).

## Project structure

- `app/src/main/java/dev/hermesgadget/` — `MainActivity.kt` (face, setup
  overlay, pairing, hold-to-talk), `SettingsStore.kt` (host/port persistence),
  network/HMAC audio code
- `app/src/test/java/dev/hermesgadget/SettingsTest.kt` — settings unit tests
- `dist/hermes-gadget-wearos-0.5.0-debug.apk` + `dist/SHA256SUMS`

## Testing

- `./gradlew testDebugUnitTest` — pure-JVM tests for settings validation and
  persistence; no watch/network required.
- Device verification: first-run setup screen, `Test` reachability check,
  pairing-code approval on the Hermes host, hold-to-talk audio stream.

## Conventions

- **No baked endpoint/token**: gateway host + port (default `8765`) live in
  `SettingsStore` and are entered in the in-app Setup screen; never add a
  BuildConfig/string default. Swipe down on READY reopens Setup.
- Gateway: LAN `ws://host:port` (no TLS yet), HMAC-SHA256 challenge auth,
  PCM16 16 kHz audio; keep the Hermes gadget pairing code format
  `hermes gadget v1|<deviceId>|<nonce>`.
- Attribution: mascot artwork / pixel font from the MIT-licensed Hermes Agent
  / Hermes Gadget project by Nous Research — keep the attribution + "not
  affiliated with Nous Research" line in the README; Mobvoi/TicWatch
  disclaimers stay.
- Releases: tag `vX.Y.Z` + GitHub release with the APK in `dist/` + checksum.

## Git workflow

- `main` is the source of truth; check `git status --short` and
  `git log @{u}..HEAD`; no force-push. Release identity:
  `jakepi-bot <jakepi-bot@users.noreply.github.com>`.

## Boundaries

- ✅ Always: run unit tests; keep Setup visible and functional whenever no
  gateway URL is saved; keep the UI usable on round 466×466 screens.
- ⚠️ Ask first: changing the wire protocol/auth, permissions, settings keys,
  package name, or default port; adding dependencies.
- 🚫 Never: hard-code a host, IP, token or personal endpoint; commit
  `local.properties`, keystores, `app/build/`, or real recorded audio.

## Gotchas

- The gateway must already have the gadget plugin enabled and the watch
  approved (`hermes pairing approve gadget <CODE>`); pairing re-runs after
  reinstall/clear-data because the device id changes.
- Requires `RECORD_AUDIO`; `FLAG_KEEP_SCREEN_ON` keeps the socket alive only
  while the app is visible.
- Setup `Test` checks TCP/WebSocket reachability only — it does not prove the
  gateway reports the plugin enabled.
- APKs under `dist/` are debug builds; don't present them as release-signed.
