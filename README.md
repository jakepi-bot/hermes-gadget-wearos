# Hermes Gadget for Wear OS

A small Wear OS client for the **Hermes gadget** plugin. It uses the Hermes
gadget device face (pixel-art mascot, 5×7 bitmap font, full-screen
hold-to-talk gesture) instead of a conventional card/button chat UI.

## Package & version

- Package: `dev.hermesgadget`
- Version: `0.5.0`

## Requirements

- **Watch**: Wear OS 4+ (Android 13+)
- **Build**: JDK 17+ (JDK 21 recommended), Android SDK Platform 34
- **Gradle**: 8.7 (wrapper included)
- **Gateway**: LAN `ws://` connection (no TLS yet); the connection stays up
  while the app is visible (`FLAG_KEEP_SCREEN_ON`).
- **Microphone**: `RECORD_AUDIO` permission required.

## Hermes plugin side

Install and configure the gateway plugin:

```bash
hermes plugins install gadget --enable --yes-deps
hermes config set platforms.gadget.enabled true
hermes config set platforms.gadget.extra.host <host>
hermes gadget info
```

Then pair the watch:

```bash
hermes pairing approve gadget <CODE>
```

## Build & install

```bash
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the project in Android Studio and run the `app` configuration on the
watch. A prebuilt debug APK and its checksum are in `dist/`.

## First-run setup screen

When no gateway URL is saved, a **Setup** overlay appears on the ready face.
Enter the gateway host and port (default `8765`) and press Save. The screen
offers:

- **Test** — TCP/WebSocket reachability check against `<host>:<port>`
  (shows OK/Fail without crashing).
- **Save** — persists host/port.
- **Reset** — clears saved values and reconnects.
- **Close** — returns to the face.

After Save, the Setup panel hides and the face switches to PAIRING when paired,
otherwise to READY (offline if not connected).

### Reopening settings later

On the READY face (full-screen, status dot), swipe down quickly (a vertical
motion of roughly 30× density pixels). This does not interfere with the
hold-to-talk flow.

## Pairing code flow

When the gadget connects but is not yet paired, the face shows the pairing
code:

```
hermes gadget v1|<deviceId>|<nonce>
```

On the Hermes host, run:

```bash
hermes pairing approve gadget <CODE>
```

Approved → the face leaves PAIRING and becomes READY.

## Hold-to-talk gesture

- Press and hold the face → "Talk" sound arcs play → release to send.
- PCM16 16 kHz audio streams to Hermes via HMAC-SHA256 challenge auth.
- No Opus dependency; faces use a 9×9 px circle status dot.

## Artifacts

- Debug APK (after build): `app/build/outputs/apk/debug/app-debug.apk`
- Staged debug APK: `dist/hermes-gadget-wearos-0.5.0-debug.apk`
- Checksums: `dist/SHA256SUMS`

## Attribution & privacy

- Mascot artwork: Nous Research's Hermes Agent mascot from the Hermes Agent
  repository (MIT, Copyright (c) 2025 Nous Research), via the Hermes Gadget
  project. Hermes Gadget is an independent community project and **not
  affiliated with or endorsed by Nous Research**.
- Pixel font table: same MIT-licensed Hermes Gadget firmware.
- Not affiliated with Mobvoi/TicWatch.
- Public build contains **no private endpoint, host, or token**. Gateway
  host/port are supplied per user via the in-app setup screen.

## License

MIT — see `LICENSE`.
