# SonosCast

Play **whatever your Android phone is playing** on a Sonos speaker, over Wi-Fi.
A free, open, no-account alternative to paid "audio streamer" apps.

- One screen: pick the speaker, press the big **Cast** button, adjust the Sonos volume.
- Lossless by default (FLAC, bit-perfect 16-bit PCM from Android's mixer), with a
  "Compatible" AAC 320 kbps fallback.
- Keeps running with the screen off; survives Wi-Fi drops; stops cleanly when you pick
  something else in the Sonos app.
- Quick Settings tile and a notification with a Stop button.
- No internet access is used. Audio only ever travels phone → speaker on your LAN.

> **Status: NOT tested against a real Sonos speaker.**
> The machine this was built on has no LAN access to Sonos hardware and no phone attached.
> What *was* verified:
> - 85 JVM unit tests, including FLAC output decoded bit-exactly by ffmpeg.
> - The signed, minified release APK on an Android 14 emulator against a scripted fake speaker
>   (`tools/fake_sonos.py`): add-by-IP discovery, topology, permission + capture-consent flow,
>   foreground service, `SetAVTransportURI`/`Play`, the live stream pulled over HTTP and decoded
>   by ffmpeg in both FLAC and AAC modes, volume read-back, give-up-with-error when the speaker
>   never fetches the stream, and Stop (speaker receives `Stop`, UI returns to Ready).
>
> What was *not* verified: a real Sonos accepting and decoding the streams, SSDP/mDNS on a real
> network, capture of real app audio (the emulator test stream was silence), Android 15/16 and
> OxygenOS behaviour, the Quick Settings tile, and long-running/screen-off stability.
> See [What to check on real hardware](#what-to-check-on-real-hardware).

| | |
|---|---|
| Package | `com.sonoscast.app` |
| Min Android | 10 (API 29) — first version with playback capture |
| Target / compile SDK | 36 |
| Built for | OnePlus 15 (Android 15/16) → Sonos Beam, but nothing is device-specific |

---

## Install (sideload)

1. Copy `SonosCast.apk` to the phone (USB, cloud drive, or `adb install SonosCast.apk`).
2. Open it from the Files app. Android will ask to allow installs from that app
   ("Install unknown apps") — allow it once, then tap **Install**.
   Play Protect may offer to scan an unknown app; that is fine.
3. Open SonosCast while on the same Wi-Fi as the Sonos.

First cast:

1. Your speaker should appear within a few seconds (auto-selected if it's the only one).
2. Tap **Cast**. Android asks for:
   - **Record audio** – required by Android for any audio capture (the microphone itself is never used);
   - **Notifications** – optional, for the "Casting…" notification with its Stop button;
   - **Start recording or casting?** – Android's screen-capture consent. This is how Android
     gates capturing other apps' audio. SonosCast takes audio only; no screen content is read.
     Android asks this *every* time you start (the consent is single-use by design).
3. Play something on the phone. Sound arrives on the Sonos after a few seconds.
4. Turn the phone's own media volume down (see [Phone volume](#phone-volume)).

Recommended on OnePlus/OxygenOS: ⋮ menu → **Allow background running…**, and leave the app's
battery setting on "Unrestricted", otherwise the system may kill the cast after a while with
the screen off.

Optional: add the **SonosCast** tile to Quick Settings. Tapping it while casting stops the
cast; tapping it while idle opens the app and goes straight to Android's consent prompt for
the last-used speaker.

---

## How it works

```
 other apps ──► Android mixer ──► AudioPlaybackCapture (MediaProjection)
                                        │ 16-bit stereo PCM @ native rate (48 kHz or 44.1 kHz)
                                        ▼
                         encoder (FLAC │ WAV │ AAC-LC/ADTS)
                                        ▼
                           ring buffer (~4 s of encoded chunks)
                                        ▼
            tiny HTTP/1.1 server on the phone's Wi-Fi address (port 8090+)
                                        ▲
        Sonos pulls  GET /<random-token>/stream.flac      (endless response)
                                        ▲
   UPnP/SOAP to the speaker (port 1400): SetAVTransportURI → Play,
   then GetTransportInfo/GetMediaInfo every 2 s; volume via RenderingControl
```

### Capture
- `MediaProjection` + `AudioPlaybackCaptureConfiguration` matching `USAGE_MEDIA`, `USAGE_GAME`
  and `USAGE_UNKNOWN`, read with `AudioRecord` on an urgent-audio-priority thread.
- Runs in a foreground service of type `mediaProjection`. Following the Android 14+ rules the
  service is started (and `startForeground` called) *after* the user consents and *before*
  `getMediaProjection()`; a `MediaProjection.Callback` is registered, and `onStop` (status-bar
  chip on Android 15+, or the system revoking capture) ends the cast cleanly with an explanation.
- On Android 14+ the consent dialog is opened pre-set to "entire screen"
  (`MediaProjectionConfig.createConfigForDefaultDisplay()`); the "single app" mode is meaningless for audio.
- **No virtual display is ever created.** Besides being unnecessary, that matters on Android 15
  QPR1+/16, where screen projections are stopped when the phone locks: in AOSP that rule only
  applies to sessions that have a virtual display, so audio-only capture continues with the screen
  locked. (Unverified on OxygenOS — see checks below.)
- A partial wake lock and a Wi-Fi lock are held while casting.
- **Silence keep-alive:** if Android delivers no audio at all (nothing is playing), exact
  real-time silence is injected so the speaker never sees the stream stall. Silence is only
  inserted during a complete stall, never to "catch up", so clock drift cannot punch holes in music.

### Sample rate — no resampling anywhere
The app asks Android for the phone's native mixer rate (`PROPERTY_OUTPUT_SAMPLE_RATE`). If it is
44.1 kHz it captures at 44.1 kHz; otherwise (virtually every modern phone, including OnePlus) at
**48 kHz**. Sonos plays both rates natively, so the samples the mixer produced are the samples the
speaker decodes — there is no resampler in the app and therefore no resampling artefacts. Forcing
44.1 kHz would have added a conversion for no benefit.

### Formats

| UI setting | Format on the wire | Sonos URI | Notes |
|---|---|---|---|
| **Lossless** (default) | FLAC, 16-bit stereo, 4096-sample frames, ~700–1000 kbps for music | `http://phone:port/<token>/stream.flac` + DIDL `http-get:*:audio/flac:*` | Bit-exact. Encoder written for this app (fixed predictors + partitioned Rice + adaptive mid/side). |
| Lossless + ⋮ "Lossless as WAV" | WAV/PCM 16-bit, header sizes `0xFFFFFFFF`, 1411–1536 kbps | `http://…/stream.wav` + DIDL `audio/wav` | Escape hatch if a firmware dislikes the FLAC stream. A WAV header cannot say "endless"; a player that honours the size field stops after ≈6 h. |
| **Compatible** | AAC-LC 320 kbps in ADTS (Android `MediaCodec`) | `x-rincon-mp3radio://phone:port/<token>/stream.aac` + radio DIDL | Uses Sonos' internet-radio path, the most battle-tested way to play an endless stream. Lossy, but transparent at 320 kbps. |

**Why FLAC is the default.** Sonos decodes FLAC natively at 44.1/48 kHz, and FLAC is a *streamable*
format: every frame is self-delimiting, carries a sync code and CRCs, and the stream header can
declare "length unknown". That is why the long-established AirPlay→Sonos bridge AirConnect uses
FLAC over plain HTTP as its default for Sonos. WAV, by contrast, has a 32-bit length field that
must lie for a live stream, and players differ in how they treat the lie. AAC through the radio
path is the conservative fallback: it is what thousands of internet radio stations send to Sonos
every day, at the cost of being lossy and depending on the phone's AAC encoder.

Details that are there for robustness:
- The HTTP response has no `Content-Length` and is delimited by connection close — exactly what
  an Icecast/Shoutcast station does. `HEAD` is answered with headers only; `Range` is accepted
  and ignored (a live stream has no past); unknown paths get 404, other methods 405.
- Every connection gets its own well-formed stream: the FLAC header, then frames **renumbered
  from 0** (header CRC-8 and frame CRC-16 recomputed per client), starting ~2 s behind the live
  edge so the speaker's buffer fills immediately. Sonos reconnecting or probing twice is harmless.
- Digital silence is sent as *uncompressed* FLAC frames. Compressed, a silent frame is ~14 bytes;
  a speaker waiting for a certain number of bytes before it starts would wait forever if you press
  Cast before pressing play.
- The stream path contains a random per-session token, so other devices on the LAN cannot guess
  the URL and listen in.
- A client that stops reading is dropped after 8 s rather than blocking anything.

### Discovery
1. **SSDP**: `M-SEARCH` for `urn:schemas-upnp-org:device:ZonePlayer:1` to `239.255.255.250:1900`
   (and the broadcast address), sent four times over 1.5 s from a socket pinned to the Wi-Fi
   network, with a `MulticastLock` held.
2. If SSDP finds nothing: **mDNS** browse for `_sonos._tcp` via `NsdManager`.
3. Plus any address added manually (⋮ → *Add speaker by IP…*) and every address that worked
   before (cached), so networks that block multicast still work after the first success.
4. One answering player is asked for the household **topology**
   (`ZoneGroupTopology.GetZoneGroupState`). The picker lists one entry per group — e.g.
   "Living Room" or "Living Room + Kitchen" — hiding bonded surrounds/subs, the second half of
   stereo pairs and Boost/Bridge devices. If topology is unavailable, each player's
   `device_description.xml` (`roomName`, model, `UDN`) is used instead.

### Playback control
- Commands go to the **group coordinator** (looked up again from topology right before casting,
  so a room that has since been grouped still works).
- `AVTransport.SetAVTransportURI` (with DIDL-Lite metadata; retried once without metadata if the
  speaker rejects it) → `Play`.
- Every 2 s: `GetTransportInfo` + `GetMediaInfo`.
  - URI is no longer ours → you chose something else in the Sonos app → casting stops, and the
    speaker is left alone (no `Stop` is sent).
  - Stopped/paused during start-up, right after a network stall, or with an error status →
    treated as a hiccup: `SetAVTransportURI` + `Play` are re-sent, up to 3 times.
  - Stopped/paused after stable playback with no sign of trouble → you stopped it in the Sonos
    app → casting stops.
  - "Playing" but nobody has fetched the stream for 15 s → re-sent as well.
- **Volume**: `RenderingControl.GetVolume/SetVolume` for a single room;
  `GroupRenderingControl` (snapshot + `SetGroupVolume`) on the coordinator for groups. The slider
  follows changes made elsewhere (polled every 3 s while the app is open).
- On Stop, `AVTransport.Stop` is sent only if the speaker is still playing our stream.

### Resilience
- **Wi-Fi drop / new IP address**: status becomes *Reconnecting*; capture keeps running. When
  Wi-Fi is back the HTTP server is rebound to the new address, the speaker is re-located (cached
  address first, full discovery if it moved) and `SetAVTransportURI` + `Play` are issued again.
  Gives up after 10 minutes without Wi-Fi, or 3 minutes with Wi-Fi but no speaker.
- All speaker traffic is bound to the Wi-Fi network explicitly, so it works on Wi-Fi without
  internet and with mobile data preferred.
- The service is a foreground service; leaving the app does not affect the cast. If Android
  kills the whole process, the capture permission dies with it (Android does not allow restoring
  it silently) — you will need to press Cast again.

---

## Things to know

### Delay
Sonos buffers network streams. Expect roughly **2–5 seconds** between the phone and the
speaker (the app itself adds well under 0.2 s). Fine for music, podcasts, radio; **not** usable for
watching video (no lip-sync) or for games.

### Phone volume
The phone keeps playing through its own speaker/headphones too. Android's playback capture taps
each app's audio *before* the device's media-volume stage, so on stock Android the level sent to
Sonos does not depend on the phone's media volume — turn the phone down (or to zero) and use the
slider in SonosCast. Volume set *inside* an app (e.g. YouTube's own slider) does affect the cast.
If your phone goes silent on the Sonos at media volume zero (some vendor builds treat "muted"
specially), keep it one step above zero.

### Apps that cannot be captured
Android lets each app decide. Captured only if the app plays with a media/game/unknown usage
**and** allows capture (the default for apps targeting Android 10+):
- **Not captured:** DRM-protected playback (Netflix, Disney+, Prime Video…), phone/VoIP calls,
  and apps that opt out with `allowAudioPlaybackCapture="false"` or a restrictive capture policy —
  several music subscription apps do this (reports commonly name Spotify, Amazon Music and others;
  it can change with app versions). These just stay silent on the Sonos.
- **Typically captured:** browsers, YouTube, podcast and radio apps, local music players, games.
- Apps that have their own Sonos/Cast/Spotify-Connect button are better served by that button.

### Sonos Beam specifics
The Beam switches away from TV audio to the cast like for any music source. With *TV Autoplay*
enabled in the Sonos app the Beam takes TV audio back as soon as the TV sends sound, which
SonosCast will see as "switched to another source" and stop.

### Privacy & security
No analytics, no accounts, no internet requests. The only network peers are Sonos players on
your LAN (plain HTTP on port 1400 — that is the Sonos local API) and the speaker fetching the
stream from the phone. While casting, the stream is served to anyone on the LAN who knows the
random URL.

---

## Building

Requirements: JDK 17+ (built with 21), Android SDK with `platforms;android-36` and
`build-tools;36.0.0`. Point `local.properties` at the SDK (`sdk.dir=/path/to/Sdk`).

```bash
./gradlew --no-daemon testReleaseUnitTest assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

Release signing reads `../sonos-cast-keys/keystore.properties` (outside the repository; override
with `-Psonoscast.keystoreProperties=/path`). Its keys are `storeFile`, `storePassword`,
`keyAlias`, `keyPassword`. Without that file the release APK is left unsigned. **Keep the
keystore**: Android only installs updates signed with the same key.

The release build is minified with R8. The app uses no reflection, serialization or JNI, so the
default Android/Compose rules are sufficient (`app/proguard-rules.pro` only keeps line numbers).

Toolchain: AGP 8.13.2, Gradle 8.14.3, Kotlin 2.2.21, Compose BOM 2025.10.01. Runtime dependencies
are limited to Compose/Material 3, AndroidX core/activity/lifecycle and kotlinx-coroutines; the
HTTP server, SSDP, SOAP and the FLAC encoder are implemented in this repository.

### Tests

```bash
./gradlew --no-daemon testReleaseUnitTest
```

JVM unit tests (no device needed) cover:
- **FLAC**: stream/frame header layout, CRC-8/CRC-16 against reference vectors, extended UTF-8
  frame numbers, and encode→decode **round trips** through an independent strict decoder in the
  test sources (music-like signals, white noise, full-scale extremes, silence, mono, DC, short
  and odd block sizes, randomised inputs). If `ffmpeg` is installed, its decoder is also required
  to reproduce the input bit-exactly.
- **WAV** header and PCM framing, **ADTS** header bits, the silence keep-alive timing.
- **Ring buffer**: ordering, slow-reader skipping, prebuffer cursor, blocking/closing, concurrency.
- **HTTP**: request parsing (Sonos-style headers, Range, malformed input) and the real server over
  loopback sockets (GET stream decodes as FLAC, two clients, HEAD, 404/405, garbage, disconnects,
  port fallback).
- **Sonos**: exact SOAP envelopes (`SetAVTransportURI` with escaped DIDL, `Play`, `Stop`,
  `SetVolume`, group volume), response/fault parsing (`GetVolume`, `GetTransportInfo`,
  `GetMediaInfo`), SSDP response parsing, device description parsing, ZoneGroupState →
  coordinator/visible members/groups, the client against a scripted transport, and speaker
  resolution fallbacks.

### Testing without a speaker

`tools/fake_sonos.py` is a small stand-in for a Sonos player (Python 3, no dependencies). It
answers the control calls SonosCast makes and, on `Play`, pulls the stream like a speaker would
and writes it to a file you can inspect with ffmpeg. Run it on a computer on the same Wi-Fi and
add the computer's address in the app via ⋮ → *Add speaker by IP…*:

```bash
python3 tools/fake_sonos.py --advertise-host <computer-ip> --out capture.flac
ffmpeg -i capture.flac -f null -      # after stopping the cast: should report no errors
```

### Layout

```
app/src/main/java/com/sonoscast/app/
  audio/    FLAC encoder, WAV, ADTS, format/framer definitions, silence keep-alive   (pure Kotlin)
  stream/   ring buffer, HTTP request parser, streaming HTTP server                  (pure Kotlin)
  sonos/    SOAP, DIDL, SSDP, device description, topology, control client          (pure Kotlin)
  cast/     capture, AAC encoder, cast session/state machine, foreground service,
            Wi-Fi monitor, discovery repository, preferences                         (Android)
  tile/     Quick Settings tile
  ui/       single Compose screen, view model, theme
```

---

## What to check on real hardware

Nothing below could be verified without a speaker. In rough order of importance:

1. **Does Lossless (FLAC) start and keep playing on the Beam?** If not, try **Compatible**, then
   ⋮ → *Lossless as WAV*. Whatever happens, ⋮ → **Copy debug log** captures the speaker's HTTP
   requests, every SOAP error code and all state changes — that log is what's needed to fix it.
2. **Start-up time and delay** in each mode, and whether pressing Cast *before* starting music
   (stream begins with silence) starts just as reliably — particularly in Compatible mode, where
   the AAC encoder makes silence very small.
3. **Screen off / locked for 10+ minutes**: does audio continue? If Android 15/16 on the OnePlus
   stops the capture on lock (status "Android stopped the audio capture"), the workaround is
   `adb shell appops set com.sonoscast.app PROJECT_MEDIA allow`. If it is killed silently instead,
   that is battery management — set the app to Unrestricted.
4. **Stopping from the Sonos app** (pause, and separately: start another source / TV audio) —
   SonosCast should stop by itself within a few seconds and not fight back. Pausing within the
   first ~12 s of a cast is deliberately treated as a start-up hiccup and retried.
5. **Wi-Fi off for 20 s, then on** while casting — should show Reconnecting and resume unaided.
6. **Phone media volume at zero** — is the Sonos level unaffected on OxygenOS?
7. **Volume slider**, and with the Beam grouped with another room: group volume and that the
   cast goes to the whole group.
8. **Quick Settings tile** start/stop, and the notification's Stop button.
9. Long session (2 h+) in Lossless: no drift, drop-outs or growing delay.

## Limitations

- Android asks for capture consent on every start; that cannot be avoided by a normal app.
- A few seconds of latency; no video sync.
- Apps that opt out of capture, DRM content and calls are silent.
- 16-bit only (Android's capture path; ample for a Beam).
- One cast target (one Sonos group) at a time; grouping is done in the Sonos app.
- IPv4 Wi-Fi only; phone and speaker must be able to reach each other directly (no client
  isolation / guest network).
- A future Android version that enforces the local-network permission for all apps would need
  a small update (declare/request that permission).

## Licence

Personal project; no warranty. "Sonos" is a trademark of Sonos, Inc.; this app is not affiliated
with or endorsed by Sonos.
