# Speakercast Privacy Policy

**Effective date: 6 December 2026**

Speakercast is an Android app that plays the sound from your phone on a Sonos speaker over your
Wi-Fi network. It is developed by Max Kendall, an individual developer ("I", "me").

Contact: **max@maxkendall.com**

## Summary

- No account. No ads. No analytics. No tracking.
- Speakercast does not collect any data, and nothing is sent to me or to any third party.
- Audio is streamed only over your local network, to the speaker you select. It is never
  recorded, stored, or sent to the internet.
- Everything the app remembers stays on your phone.

## Audio

When you press **Cast** and accept Android's capture prompt, Speakercast captures the audio that
other apps play on your phone. That audio is held in memory for a few seconds, encoded, and
streamed over your Wi-Fi network to the speaker you chose. It is not written to storage and is
not sent to the internet.

- Speakercast does **not** use the microphone and does **not** record or read the screen.
- Capture runs only while you are casting. While it runs, Android shows an ongoing
  notification with a **Stop** button, and you can stop at any time from the app, the
  notification, or the Quick Settings tile.
- While casting, the stream is available on your local network at an address containing a
  random code that changes for each session. The stream is not encrypted, because Sonos
  speakers use plain HTTP on the local network. A device on your network that learned that
  address could listen while you are casting.

## Information stored on your device

Speakercast stores the following in its private app storage on your phone. It never leaves your
device, and it is excluded from Android cloud backup and device-to-device transfer:

- the speakers found on your network (room name, model, device ID and local IP address);
- any speaker IP addresses you typed in yourself;
- your settings (selected speaker, audio quality, WAV option);
- whether you have already been shown the notification prompt and the capture notice.

Uninstalling the app, or clearing its data in Android's settings, deletes all of it.

## Diagnostic log

To help with troubleshooting, Speakercast keeps a short diagnostic log (up to 400 lines) in
memory while the app is running. It contains technical events such as speaker names and local
IP addresses, connection attempts and error codes. It contains no audio. It is not saved to
storage and is not sent anywhere.

If you choose **Copy debug log** in the menu, the log is copied to your phone's clipboard,
together with the app version, Android version and phone model. It goes nowhere else unless
you paste it somewhere yourself.

## Network use

Speakercast communicates only with devices on your local network:

- it searches your Wi-Fi network for speakers (SSDP and mDNS discovery);
- it sends control commands (play, stop, volume) to speakers it found there, or at a local
  address you entered yourself;
- the speaker you selected fetches the audio stream from your phone.

The app enforces this: it only connects to private and link-local network addresses
(10.x.x.x, 172.16–31.x.x, 192.168.x.x and 169.254.x.x) and refuses any other address, whether
typed in or reported by a device on the network. It does not contact any server operated by
me or by anyone else. The speaker receives the
stream address and the title "Speakercast (phone audio)" so that it can play the stream. How your
speaker and its manufacturer handle information is covered by the manufacturer's own privacy
policy, which I do not control.

The **About** screen contains links to this policy and to the source code. Tapping one opens
it in your web browser, which is then subject to that website's own practices.

## Permissions

| Permission | Why Speakercast needs it |
|---|---|
| Record audio (`RECORD_AUDIO`) | Android requires this for any app that captures the sound other apps are playing. Android may label it "Microphone", but Speakercast never listens to the microphone. |
| Screen capture / casting consent (system prompt, shown each time you start) | Android's capture of app audio is part of its screen-capture feature. Speakercast takes only the audio and never the screen. |
| Foreground service, media projection (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`) | Keeps casting running when you leave the app or turn the screen off, with a visible notification. |
| Notifications (`POST_NOTIFICATIONS`) | Shows the "casting" notification with its Stop button, and tells you if casting stopped unexpectedly. Optional. |
| Network access (`INTERNET`) | Needed for any network communication on Android, including on your own Wi-Fi. Speakercast uses it only to talk to speakers on your local network. |
| View network and Wi-Fi state (`ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`) | To know whether the phone is on Wi-Fi and what its address on that network is. |
| Wi-Fi multicast (`CHANGE_WIFI_MULTICAST_STATE`) | To receive the replies when searching your network for speakers. |
| Prevent phone from sleeping (`WAKE_LOCK`) | Keeps the phone and Wi-Fi awake while casting so the sound doesn't cut out with the screen off. Released as soon as casting stops. |

Speakercast does not request location, contacts, storage, camera, or phone permissions.

## Third parties

Speakercast contains no advertising, analytics, or crash-reporting software, and no other
third-party services. No data is sold or shared, because none is collected.

If you install Speakercast from Google Play, Google may collect information about installs and
crashes under its own privacy policy. That happens outside the app.

## Children

Speakercast is a general-purpose utility and is not directed at children. It does not collect
personal information from anyone, including children.

## Changes to this policy

If this policy changes, the updated version will be published at
<https://speakercast.maxkendall.com/privacy> and in the app's source repository, with a new
effective date.

## Contact

Questions about this policy: **max@maxkendall.com**

Speakercast is an independent app and is not affiliated with, endorsed by, or sponsored by
Sonos, Inc. Sonos is a trademark of Sonos, Inc.
