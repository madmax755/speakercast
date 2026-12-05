# Speakercast

Play **whatever your Android phone is playing** on a Sonos speaker, over Wi-Fi.
Free, open source, no account, no ads, no tracking.

> Speakercast is an independent app and is not affiliated with, endorsed by, or sponsored by
> Sonos, Inc. Sonos is a trademark of Sonos, Inc.

| | |
|---|---|
| Package | `com.maxkendall.speakercast` |
| Min Android | 10 (API 29), the first version with playback capture |
| Target / compile SDK | 36 |
| Privacy policy | [PRIVACY.md](PRIVACY.md) · <https://speakercast.maxkendall.com/privacy> |

## Features

- One screen: pick the speaker, press **Cast**, adjust the speaker volume.
- Lossless by default (FLAC, bit-exact 16-bit PCM from Android's mixer), with a
  "Compatible" AAC 320 kbps fallback and an optional WAV mode.
- Finds speakers automatically (SSDP, then mDNS), or add one by IP address. Groups are
  shown as one target with group volume.
- Keeps running with the screen off, recovers from Wi-Fi drops, and stops by itself when
  you pick something else in the Sonos app.
- Quick Settings tile, and an ongoing notification with a **Stop** button while audio is shared.
- Audio only travels phone → speaker on your local network. Nothing is recorded, saved,
  or sent to the internet.

Things to know:

- **Delay.** Sonos speakers buffer network streams, so expect roughly 2–5 seconds of delay.
  Fine for music, podcasts and radio; not usable for video or games.
- **Phone volume.** The phone keeps playing through its own speaker too. Turn the phone's
  media volume down and use the volume slider in the app.
- **Some apps can't be captured.** Android lets each app opt out. DRM video apps, some music
  subscription apps and phone calls stay silent on the speaker.
- **Consent every time.** Android asks for capture consent on every start; an app cannot
  avoid that.
- Local network only: speakers must be at a private or link-local IPv4 address (10.x,
  172.16–31.x, 192.168.x, 169.254.x). Anything else is refused.
- IPv4 Wi-Fi only, one target (one speaker or group) at a time. Phone and speaker must be
  able to reach each other directly (no guest network / client isolation).

## How it works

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

- **Capture** uses `MediaProjection` with an `AudioPlaybackCaptureConfiguration` (media, game
  and unknown usages). Only audio is taken: no virtual display is created and the microphone
  is never opened. It runs in a foreground service of type `mediaProjection`, started only
  after the user accepts Android's capture consent. A one-time in-app disclosure is shown
  before the first consent prompt.
- **Streaming.** The phone serves a live stream over plain HTTP on the Wi-Fi interface. The
  URL contains a random per-session token. When nothing is playing, silence is sent so the
  speaker never sees the stream stall.
- **Control.** Speakers are driven through their local UPnP API (plain HTTP on port 1400,
  which is why the app permits cleartext traffic). All traffic is bound to the Wi-Fi network.
- **No third-party SDKs.** Runtime dependencies are Compose/Material 3, AndroidX
  core/activity/lifecycle and kotlinx-coroutines. The HTTP server, SSDP, SOAP and the FLAC
  encoder are implemented in this repository.

Source layout:

```
app/src/main/java/com/maxkendall/speakercast/
  audio/    FLAC encoder, WAV, ADTS, stream formats, silence keep-alive      (pure Kotlin)
  stream/   ring buffer, HTTP request parser, streaming HTTP server          (pure Kotlin)
  sonos/    SOAP, DIDL, SSDP, device description, topology, control client   (pure Kotlin)
  cast/     capture, AAC encoder, cast session, foreground service,
            Wi-Fi monitor, speaker discovery, preferences                    (Android)
  tile/     Quick Settings tile
  ui/       single Compose screen, view model, theme
  util/     in-memory diagnostic log
```

## Building

Requirements:

- JDK 17 or newer (developed with JDK 21)
- Android SDK with `platforms;android-36` and `build-tools;36.0.0`
- `local.properties` in the repository root pointing at the SDK: `sdk.dir=/path/to/Android/Sdk`
  (or set `ANDROID_HOME`)

```bash
./gradlew testDebugUnitTest     # JVM unit tests, no device needed
./gradlew assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
./gradlew bundleRelease         # app/build/outputs/bundle/release/app-release.aab
```

### Release signing

Signing material is never stored in the repository. The release build reads a
properties file from **outside** the repo, by default
`../sonos-cast-keys/freecast-upload.properties` relative to the repository root. Use another
location with:

```bash
./gradlew bundleRelease -Pspeakercast.keystoreProperties=/absolute/path/to/file.properties
```

Format of the file (placeholder values):

```properties
storeFile=/absolute/path/to/release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```

If the file is missing, the release bundle/APK is still built but left unsigned.
`*.jks`, `*.keystore`, `keystore.properties` and `*-upload.properties` are git-ignored as a
safety net. Keep the
keystore safe: updates must be signed with the same key.

The release build is minified with R8; `app/proguard-rules.pro` only keeps line numbers.

## Store screenshots

The Play Store phone screenshots are rendered from the real `MainScreen` composables with fake
state, using Roborazzi on Robolectric (no device needed):

```bash
./gradlew storeScreenshots      # 1080x2400 PNGs -> ../speakercast-store/screenshots/
```

Use `-Pspeakercast.storeDir=/path` for another destination. These tests live in
`app/src/test/.../screenshots/` and are skipped by the normal `testDebugUnitTest` run.

## Testing without a speaker

`tools/fake_sonos.py` is a small stand-in for a speaker (Python 3, no dependencies). It
answers the control calls Speakercast makes and, on `Play`, pulls the stream like a speaker
would and writes it to a file. It does not answer discovery, so add it by address.

On a LAN, run it on a computer on the same Wi-Fi, then in the app use ⋮ → *Add speaker by IP…*
with the computer's address:

```bash
python3 tools/fake_sonos.py --advertise-host <computer-ip> --out capture.flac
ffmpeg -i capture.flac -f null -     # after stopping the cast: should report no errors
```

With an Android emulator (the guest reaches the host as `10.0.2.2`):

```bash
adb emu redir add tcp:8090:8090
python3 tools/fake_sonos.py --advertise-host 10.0.2.2 --rewrite-host 127.0.0.1 --out capture.flac
```

## Privacy

No account, no ads, no analytics, no data collection. See [PRIVACY.md](PRIVACY.md).

## Disclaimer

Speakercast is an independent app and is not affiliated with, endorsed by, or sponsored by
Sonos, Inc. Sonos is a trademark of Sonos, Inc.

## License

MIT. Copyright (c) 2026 Max Kendall. See [LICENSE](LICENSE).
