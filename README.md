# Speakercast

**Free, open-source Android app to cast any phone audio to Sonos speakers over Wi-Fi — FLAC lossless, AAC 320 kbps, or WAV. Zero ads, zero subscriptions.**

[![CI](https://github.com/madmax755/speakercast/actions/workflows/ci.yml/badge.svg)](https://github.com/madmax755/speakercast/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](https://speakercast.maxkendall.com)
[![Website](https://img.shields.io/badge/Website-speakercast.maxkendall.com-0f766e)](https://speakercast.maxkendall.com)

Speakercast captures the audio other apps are already playing and streams it to a Sonos speaker or group on your local network. No account, no cloud, no tracking.

> Speakercast is an independent app and is not affiliated with, endorsed by, or sponsored by Sonos, Inc. Sonos is a trademark of Sonos, Inc.

<p align="center">
  <img src="docs/screenshots/01-ready.png" width="180" alt="Speakercast ready to cast to Living Room, with Lossless quality selected">
  <img src="docs/screenshots/02-casting.png" width="180" alt="Speakercast casting to Living Room">
  <img src="docs/screenshots/03-casting-dark.png" width="180" alt="Speakercast casting in dark mode">
  <img src="docs/screenshots/04-quality-compatible.png" width="180" alt="Compatible quality selected, AAC 320 kbps">
  <img src="docs/screenshots/05-how-it-works.png" width="180" alt="How Speakercast works sheet">
</p>

## Features

- **Any audio app.** Uses Android's playback capture (`AudioPlaybackCapture` via `MediaProjection`) so music, podcasts, radio, and anything else the phone plays can go to the speaker. Apps that opt out of capture, DRM video, and phone calls stay silent.
- **FLAC, AAC, or WAV.** Lossless FLAC is the default (bit-exact 16-bit stereo). Compatible mode sends AAC-LC at 320 kbps. An advanced option serves lossless audio as uncompressed WAV.
- **Quick Settings tile.** Start or stop casting from the notification shade.
- **Background playback.** Keeps streaming with the screen off, and recovers after Wi-Fi drops.
- **Local Wi-Fi only.** Audio travels from the phone to the speaker on your network. No account, no ads, no analytics, and nothing is recorded or sent to the internet.
- **Speakers and groups.** Finds Sonos speakers automatically (SSDP, then mDNS), or add one by IP. A group is one target with group volume.

Good to know:

- Sonos buffers network streams, so expect about 2–5 seconds of delay. Fine for music, podcasts, and radio; not for video or games.
- The phone keeps playing through its own speaker. Turn the phone's media volume down and use the volume slider in the app.
- Android asks for capture consent every time casting starts.
- Requires Android 10 (API 29) or newer, IPv4 Wi-Fi, and a speaker the phone can reach directly. Speakers must be at a private or link-local address.

## Download

| | |
|---|---|
| Website | [speakercast.maxkendall.com](https://speakercast.maxkendall.com) |
| APK | [GitHub Releases](https://github.com/madmax755/speakercast/releases) — signed `Speakercast-1.0.0.apk` |
| Google Play | Coming soon. The public Play listing is not live yet. |

On Android, allow installs from your browser or files app if you sideload the APK.

## Build from source

Requirements:

- JDK 17 or newer (CI and development use JDK 21)
- Android SDK with `platforms;android-36` and `build-tools;36.0.0`
- `local.properties` with `sdk.dir=/path/to/Android/Sdk`, or `ANDROID_HOME`

```bash
./gradlew :core:test        # JVM unit tests, no device or Android SDK needed
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew bundleRelease     # app/build/outputs/bundle/release/app-release.aab
```

### Release signing

Signing material is never stored in this repository. The release build reads a properties file from **outside** the repo, by default `../sonos-cast-keys/freecast-upload.properties` relative to the repository root. Override it with:

```bash
./gradlew :app:bundleRelease --no-daemon --max-workers=2 \
  -Dorg.gradle.jvmargs='-Xmx1280m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8' \
  -Pkotlin.compiler.execution.strategy=in-process \
  -Pspeakercast.keystoreProperties=/absolute/path/to/file.properties
./gradlew --stop
```

Placeholder format:

```properties
storeFile=/absolute/path/to/release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```

If that file is missing, the release bundle or APK is still built but left unsigned. `*.jks`, `*.keystore`, `keystore.properties`, and `*-upload.properties` are git-ignored.

The release build is minified with R8. `app/proguard-rules.pro` only keeps line numbers.

The release AAB includes native symbols under `BUNDLE-METADATA/com.android.tools.build.debugsymbols/` for Google Play. AndroidX ships `libandroidx.graphics.path.so` already stripped. Its fallback metadata preserves the shipped ELF's build ID and exported `JNI_OnLoad` symbol for each ABI. The dependency has no local function symbols or source-line information to recover. The fallback needs no NDK and stays in bundle metadata, outside the APK modules.

### Publish to Google Play internal testing

1. Update `versionName` and `versionCode` in `app/build.gradle.kts`. Use an `X.Y.Z` version name and a version code higher than any previously uploaded to Play. Internal and alpha currently have version code 2.
2. Merge the version bump to `main`. Push a stable tag such as `v1.0.2` on that commit. The tag must match `versionName` prefixed with `v`. Prerelease tags such as `v1.0.2-rc1` are ignored.
3. Check the **Android release** workflow and the internal testing track in Play Console. The workflow verifies the signed AAB against the Speakercast upload certificate and commits it as a completed internal release. The signed AAB is also available in the workflow artifacts and attached to the tag's GitHub Release. If a GitHub Release needs to be created, it is created without changing the latest release. Existing assets are preserved.

To publish from a branch, run **Android release** manually from the Actions tab and select the branch. The workflow uses the selected branch's Gradle version and retains the signed AAB as a workflow artifact. A version code already on Play will fail validation. If Play reports that the edit must be committed with `changesNotSentForReview`, check the release status in Play Console.

The workflow requires these repository secrets:

- `ANDROID_KEYSTORE_BASE64` containing the base64-encoded upload keystore
- `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` for that keystore
- `PLAY_SERVICE_ACCOUNT_JSON` for a service account with access to the Google Play Developer API and permission to release to testing tracks for `com.maxkendall.speakercast`

Run the mocked uploader tests with `python3 -m unittest discover -s tools -p test_play_internal_upload.py`.

## Architecture

Native Android, Kotlin, and Jetpack Compose (Material 3). No third-party audio or Sonos SDK. The HTTP server, SSDP discovery, SOAP control, and FLAC encoder are implemented in this repository.

```
 other apps ──► Android mixer ──► AudioPlaybackCapture (MediaProjection)
                                        │ 16-bit stereo PCM @ 48 or 44.1 kHz
                                        ▼
                         encoder (FLAC │ WAV │ AAC-LC/ADTS)
                                        ▼
                           ring buffer (a few seconds)
                                        ▼
            small HTTP server on the phone's Wi-Fi address (port 8090+)
                                        ▲
        the speaker pulls  GET /<random-token>/stream.flac   (endless response)
                                        ▲
   UPnP/SOAP to the speaker (port 1400): SetAVTransportURI → Play,
   then transport state polled every 2 s; volume via RenderingControl
```

- **Capture** uses `MediaProjection` with an `AudioPlaybackCaptureConfiguration` (media, game, and unknown usages). Only playback audio is taken: no virtual display, and the microphone is never opened. It runs in a foreground service of type `mediaProjection`, started only after capture consent.
- **Streaming.** The phone serves a live stream over HTTP on the Wi-Fi interface. The URL contains a random per-session token. Silence is sent when nothing is playing so the speaker does not see the stream stall.
- **Control.** Speakers are driven through their local UPnP API (HTTP on port 1400). Traffic is bound to the Wi-Fi network.

```
core/src/main/java/com/maxkendall/speakercast/
  audio/    FLAC encoder, WAV, ADTS, stream formats, silence keep-alive      (pure Kotlin)
  stream/   ring buffer, HTTP request parser, streaming HTTP server          (pure Kotlin)
  sonos/    SOAP, DIDL, SSDP, device description, topology, control client   (pure Kotlin)

app/src/main/java/com/maxkendall/speakercast/
  cast/     capture, AAC encoder, cast session, foreground service,
            Wi-Fi monitor, speaker discovery, preferences                    (Android)
  tile/     Quick Settings tile
  ui/       single Compose screen, view model, theme
  util/     in-memory diagnostic log
```

Runtime dependencies are Compose/Material 3, AndroidX core/activity/lifecycle, and kotlinx-coroutines.

## Store screenshots

Play Store phone screenshots are rendered from the real `MainScreen` composables with Roborazzi on Robolectric:

```bash
./gradlew storeScreenshots      # 1080x2400 PNGs -> ../speakercast-store/screenshots/
```

Use `-Pspeakercast.storeDir=/path` for another destination. Those tests are skipped by `./gradlew :core:test`.

## Testing without a speaker

`tools/fake_sonos.py` is a small stand-in for a speaker (Python 3, no dependencies). It answers the control calls Speakercast makes and, on `Play`, pulls the stream and writes it to a file. It does not answer discovery, so add it by address.

```bash
python3 tools/fake_sonos.py --advertise-host <computer-ip> --out capture.flac
```

In the app, use ⋮ → *Add speaker by IP…* with that computer's address.

## Privacy

No account, no ads, no analytics, no data collection. See [PRIVACY.md](PRIVACY.md) and [speakercast.maxkendall.com/privacy](https://speakercast.maxkendall.com/privacy).

## License

MIT. Copyright (c) 2026 Max Kendall. See [LICENSE](LICENSE).
