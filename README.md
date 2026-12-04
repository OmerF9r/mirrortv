# MirrorTV — free AirPlay screen mirroring receiver for Android TV

Turns an Android TV / Google TV into an AirPlay screen-mirroring target for iPhone, iPad and Mac.
No subscription, no time limits, no watermark, no resolution cap.

- Advertises itself on the local network — shows up under **Screen Mirroring** on Apple devices
- Hardware H.264 decoding straight to the screen (low latency), up to **4K / 60 fps**
- Audio (AAC-ELD for mirroring, plus AAC / ALAC / PCM for audio-only AirPlay)
- Aspect-correct letterboxing (portrait phone, landscape, Mac)
- Keeps the screen awake for as long as you watch
- Settings (remote: **Settings** button or the **Menu** key): TV name, max resolution, frame rate

![Idle screen](docs/idle.png)

## Build

Requirements: JDK 17+ and the Android SDK (API 35).

```bash
./gradlew assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the debug key so it can be sideloaded without any extra setup.

## Install on the TV

1. On the TV: **Settings → Device Preferences → About** → click **Build** 7 times to enable Developer options.
2. **Settings → Device Preferences → Developer options** → enable **USB debugging** / **Network debugging**
   (on Google TV / Android 11+: **Wireless debugging**).
3. Find the TV's IP address (**Settings → Network & Internet → your Wi‑Fi**).
4. From your computer (needs [platform-tools](https://developer.android.com/tools/releases/platform-tools)):

   ```bash
   adb connect <TV-IP>:5555         # Wireless debugging on Android 11+: use "adb pair" first, see below
   adb install -r app-release.apk
   ```

   Android 11+ wireless debugging: on the TV open *Wireless debugging → Pair device with pairing code*, then
   `adb pair <TV-IP>:<pair-port>` (enter the code) and `adb connect <TV-IP>:<port shown on the TV>`.

No computer? Upload the APK to Google Drive, install **Send Files to TV** or **Downloader** on the TV, and open the
APK from there (allow *Install unknown apps* for that app when asked).

## Use it

Open **MirrorTV** on the TV (it appears in the apps row). On your iPhone/iPad: Control Center →
**Screen Mirroring** → pick the TV's name. On a Mac: Control Center → Screen Mirroring.

Both devices must be on the same network. Keep the app in the foreground while mirroring; press Back twice to stop.

## Notes

- Ports: TCP 7000 (control) and 7100 (mirror video), falling back to random ports if taken; audio uses UDP.

- If the TV doesn't show up, check that your router doesn't block multicast/mDNS between Wi‑Fi and Ethernet,
  and that "client isolation" / guest network is off.
- "Match TV" resolution asks the sender for your TV's native resolution. iPhones mirror at most at their own screen
  resolution; Macs can send full 4K.
- If the phone disappears without stopping (Wi-Fi drop, locked), the TV goes back to the idle screen by itself.
- Video-URL casting (the "AirPlay" button inside video apps, HLS) is disabled — use Screen Mirroring.
- Protocol implementation: vendored from [serezhka/java-airplay](https://github.com/serezhka/java-airplay)
  (MIT), see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- AirPlay is a trademark of Apple Inc. This project is not affiliated with Apple.
