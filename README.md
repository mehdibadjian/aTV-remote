# aTV Remote

An Android remote control app for Apple TV built with Kotlin and Jetpack Compose, implementing Apple's Companion Link protocol over the local network along with BLE-assisted remote finding.

## Features

- **Discovery & Pairing**: Automatic Apple TV discovery via `_companion-link._tcp` mDNS/NSD (plus manual host connection) and 4-digit PIN pairing persisted securely per device.
- **iOS-Style Remote Control**: Toggleable **Touchpad** and **Clickpad** navigation surfaces, playback/menu/TV/power controls, and hardware volume button integration.
- **Find Remote**: Bluetooth Low Energy (BLE) proximity radar with haptic feedback and candidate pinning to help locate a misplaced Siri Remote.
- **Apps Launcher & Remote Keyboard**: Quick-launch installed Apple TV apps and type text from your Android keyboard directly into tvOS text fields.
- **AirPlay Casting**: Stream video/audio URLs (MP4, HLS `.m3u8`), cast local phone videos/audio over an embedded LAN HTTP range server, display JPEG photos & slideshows with transitions, and share links/media directly via the Android Share Sheet (`ACTION_SEND`).
- **Demo Mode**: Explore the full remote interface, navigation modes, AirPlay casting controls, and UI flows without a physical Apple TV on the network.

## Architecture

aTV Remote is structured as a multi-module Gradle project targeting Android 8.0+ (`minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, JDK 21, Gradle 8.11.1, AGP 8.7.3, Kotlin 2.0.21).

| Module | Type | Responsibility |
| --- | --- | --- |
| `:app` | Android Application | Jetpack Compose UI (Discovery, Pairing, Remote, AirPlay, Apps, Keyboard, Find Remote, Demo Mode), Android media bridge, Share Sheet handling, navigation, ViewModels, and release packaging. |
| `:core:protocol` | Kotlin JVM | Pure JVM implementation of the Companion Link transport, OPACK codec, HAP SRP-6a pairing, Ed25519/X25519 verification, ChaCha20-Poly1305 encryption, and loopback protocol tests. |
| `:core:airplay` | Kotlin JVM | Pure JVM AirPlay client (HAP control-channel ChaCha20-Poly1305 framing, transient & PIN pairing, XML/binary plist codecs, video/photo playback controls), embedded `Range`-capable local LAN HTTP media server, and loopback tests. |
| `:core:discovery` | Android Library | mDNS/NSD discovery for `_companion-link._tcp` and `_airplay._tcp` services, TXT capability parsing, and encrypted pairing/AirPlay credential persistence. |
| `:core:findremote` | Android Library | BLE scanning, RSSI signal filtering, trend/proximity estimation, and candidate pinning for finding a Siri Remote. |

```mermaid
flowchart TD
    app[":app (Compose UI & App Shell)"]
    discovery[":core:discovery (mDNS / NSD)"]
    protocol[":core:protocol (Companion Link & OPACK)"]
    airplay[":core:airplay (AirPlay & Local HTTP Server)"]
    findremote[":core:findremote (BLE Proximity)"]

    app --> protocol
    app --> airplay
    app --> discovery
    app --> findremote
    airplay --> protocol
    discovery --> protocol
```

## Protocol Notes

`:core:protocol` implements the Apple TV Companion Link stack on the JVM (using Bouncy Castle for cryptographic primitives):

- **Service Discovery**: Advertised over Bonjour/mDNS as `_companion-link._tcp`.
- **Pairing (`Pair-Setup`)**: HomeKit Accessory Protocol (HAP) **SRP-6a** using a 3072-bit safe prime group and **SHA-512**, exchanging TLV8 records to derive and store long-term Ed25519 identities.
- **Session Verification (`Pair-Verify`)**: Ephemeral **X25519** key agreement signed with **Ed25519** long-term keys to authenticate paired peers and derive per-direction session keys.
- **Encrypted Framing (`E_OPACK`)**: Authenticated encryption with **ChaCha20-Poly1305** using monotonically incrementing nonces over length-prefixed frames.
- **Payload Codec (`OPACK`)**: Compact Apple binary object serialization supporting maps, arrays, strings, integers, floats, booleans, dates, UUIDs, and raw byte payloads.
- **Navigation Input (Touch Session vs. Arrows)**: tvOS distinguishes between continuous touchpad/swipe gesture sessions and discrete directional button presses; the client supports both modes so you can switch smoothly between **Touchpad** and **Clickpad** controls.

## AirPlay Notes

`:core:airplay` implements AirPlay video, local media, and photo casting over Wi-Fi:

- **Discovery**: Browses `_airplay._tcp.` via crash-safe Android NSD (`SafeNsdCallbackExecutor`) and parses 64-bit `features` and `flags` masks (video, photo, audio, transient pairing, PIN/password requirements).
- **Authentication & Encryption**: Supports open receivers, AirPlay 2 transient HAP pairing (`X-Apple-HKP: 4`, M1–M4), persistent PIN pairing (`X-Apple-HKP: 3`, `/pair-pin-start` with `X-Apple-Client-Name`, M1–M6), and `Pair-Verify` reconnects over 1024-byte `uint16_le`-framed ChaCha20-Poly1305 control channels (`Control-Write-Encryption-Key` / `Control-Read-Encryption-Key`).
- **Local Media Casting**: Uses Android's Storage Access Framework (`OpenDocument` / `OpenMultipleDocuments` — no broad storage permissions required) and serves local videos/audio over an embedded HTTP/1.1 `LocalMediaHttpServer` with full `Range` (`206 Partial Content`) support and unguessable token URLs so Apple TV plays and scrubs smoothly.
- **Photos & Share Sheet**: Resizes/encodes selected images to JPEG on `Dispatchers.IO` and uploads via `PUT /photo` with transition headers (`None`, `Dissolve`, `SlideLeft`, `SlideRight`). Supports `ACTION_SEND` from other Android apps for URLs, images, videos, and audio.

## Find Remote (BLE) Notes

- **Signal Processing**: Raw BLE advertisements are smoothed using a **median-of-3** filter followed by an **Exponential Moving Average (EMA)**, **hysteresis** thresholds to reduce distance jitter, and **trend** tracking (warmer/colder feedback).
- **Android 12+ Permissions**: Requires `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` runtime permissions on Android 12 (API 31+) to scan for and inspect nearby BLE advertisements (legacy Bluetooth/location requirements apply on older Android versions).
- **Physical Limitations**: Apple's Find My network, Ultra Wideband (UWB) directional ranging on supported Siri Remotes, and rotating private Find My keys are proprietary and unavailable to third-party Android apps. As a result, Android can only estimate approximate proximity using **BLE RSSI**, which is affected by walls, furniture, hand placement, and interference. Pinning the strongest candidate helps isolate a specific nearby transmitter while walking around the room.

## Local Build & Test

Ensure **JDK 21** and the **Android SDK (API 35)** are installed (`ANDROID_HOME` configured).

```bash
# Run JVM protocol/airplay loopback tests and Android debug unit tests
./gradlew :core:protocol:test :core:airplay:test testDebugUnitTest

# Run Android Lint across all modules
./gradlew lintDebug

# Build Debug APK, Release APK, and Release AAB
./gradlew assembleDebug assembleRelease bundleRelease
```

### Versioning

Base versioning lives in `version.properties`:

```properties
VERSION_MAJOR=1
VERSION_MINOR=0
```

You can override the generated version on any local Gradle build:

```bash
./gradlew assembleRelease bundleRelease -PversionCode=42 -PversionName=1.0.42
```

By default, `app/build.gradle.kts` produces:

- `app/build/outputs/apk/debug/app-debug.apk` (uses `.debug` application ID suffix and `-debug` version suffix)
- `app/build/outputs/apk/release/app-release.apk` (minified with R8 and resource-shrunk)
- `app/build/outputs/bundle/release/app-release.aab`

For local release signing, set `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` as environment variables or Gradle properties. When unset locally, `app/build.gradle.kts` falls back to the debug signing config.

## CI & Automated Release Pipeline

### Pull Request CI (`.github/workflows/ci.yml`)

Triggered on pull requests to `main` (and manual `workflow_dispatch`):

1. Runs `:core:protocol:test`, `:core:airplay:test`, and `testDebugUnitTest`.
2. Runs `lintDebug`.
3. Builds Debug APK, Release APK, and Release AAB.
4. Uploads `test-reports`, `lint-reports` (even on failure), and `ci-apks-and-bundle` workflow artifacts.

### Automated Releases (`.github/workflows/release.yml`)

Triggered automatically on **every push/merge to `main`** (and manual `workflow_dispatch` with an optional `release_notes` input). Concurrent runs are serialized (`cancel-in-progress: false`) so an in-flight release is never interrupted.

Each run:

1. Computes the version from `version.properties` and `GITHUB_RUN_NUMBER`:
   - `versionName`: `<VERSION_MAJOR>.<VERSION_MINOR>.<run_number>`
   - `versionCode`: `<run_number>`
   - Git tag: `v<versionName>`
2. Configures release signing from GitHub Actions secrets, or falls back to an ephemeral CI-generated self-signed keystore (and adds a warning to the release notes).
3. Runs the full quality gate (`:core:protocol:test :core:airplay:test testDebugUnitTest lintDebug`).
4. Builds all artifacts with `-PversionCode` and `-PversionName`.
5. Stages and publishes these release assets to both workflow artifacts and the GitHub Release:
   - `aTV-remote-vX.Y.Z-release.apk`
   - `aTV-remote-vX.Y.Z-debug.apk`
   - `aTV-remote-vX.Y.Z-release.aab`
   - `SHA256SUMS.txt`
6. Creates/pushes the annotated git tag (if missing) and publishes or updates the GitHub Release with changelog entries, checksums, signing status, and sideload instructions.
7. Deletes the temporary keystore from the runner (`if: always()`).

### Configuring Production Signing Secrets

Add these four secrets under **Settings → Secrets and variables → Actions** in GitHub:

| Secret | Description |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | Base64-encoded contents of your release `.jks`/`.keystore` file. |
| `RELEASE_STORE_PASSWORD` | Password for the keystore. |
| `RELEASE_KEY_ALIAS` | Key alias inside the keystore. |
| `RELEASE_KEY_PASSWORD` | Password for the private key alias. |

> If any of these four secrets is unset, `release.yml` generates an ephemeral self-signed keystore for that run. Because the certificate changes on every run, Android will require uninstalling the previous CI-signed build before installing a newer one.

#### Generating a Release Keystore

```bash
keytool -genkeypair -v \
  -keystore atv-remote-release.jks \
  -alias atv-remote \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000
```

Encode it as single-line base64 for `RELEASE_KEYSTORE_BASE64`:

```bash
# Linux (GNU coreutils)
base64 -w 0 atv-remote-release.jks

# macOS
base64 -i atv-remote-release.jks | tr -d '\n'
```

Keep the `.jks` file and passwords backed up safely outside the repository (`.gitignore` already excludes `*.jks` and `*.keystore`).
