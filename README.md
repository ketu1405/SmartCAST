# SmartCAST

Zero-lag, 100% local LAN photo & 4K video casting suite built for **Android Phones**, **Android TV / Google TV**, **Amazon Fire TV Stick** (Fire OS 7/8, API 28+), **Google Cast TVs** (Chromecast, TCL, Vu, Hisense), and **DLNA Smart TVs** (Samsung, LG, Sony, Jio STB) — with **zero cloud uploads** and **zero Google Play Services** on the TV receiver.

---

## Download APKs

Always points to the latest published release (**v1.0.3**):

| App | Platform | Download |
| --- | --- | --- |
| **SmartCAST Mobile** | Android Phone (Sender & Remote Control) | [Download mobile-release.apk](https://github.com/ketu1405/SmartCAST/releases/latest/download/mobile-release.apk) |
| **SmartCAST TV** | Android TV / Google TV / Fire TV Stick | [Download tv-release.apk](https://github.com/ketu1405/SmartCAST/releases/latest/download/tv-release.apk) |

Browse all versions on the [Releases page](https://github.com/ketu1405/SmartCAST/releases).

---

## Quick Install

### Android Phone (`mobile-release.apk`)
1. Download `mobile-release.apk` on your phone from the link above.
2. Open the downloaded APK and allow **Install unknown apps** if prompted.

### Fire TV Stick / Android TV / Google TV (`tv-release.apk`)

**Option A — Via TV Downloader app**
- Open **Downloader** on your Fire TV Stick / TV and enter:
  `https://github.com/ketu1405/SmartCAST/releases/latest/download/tv-release.apk`

**Option B — Via Wi-Fi ADB**
1. Enable **ADB Debugging** on your TV / Fire TV Stick (*Settings → My Fire TV → Developer Options → ADB Debugging*).
2. Run:
   ```bash
   adb connect <tv-ip>:5555
   adb -s <tv-ip>:5555 install -r tv-release.apk
   adb -s <tv-ip>:5555 shell am start -n com.smartcast.tv/.ui.MainActivity
   ```

---

## Supported TVs (3-Tier Universal Casting)

| Mode | Protocol | TV App Needed? | Works With |
| --- | --- | --- | --- |
| **SmartCAST Pro** | mDNS (`_cinecast._tcp.`) + WebSocket + HTTP `206` | Yes (`tv-release.apk`) | Fire TV Stick, Android TV / Google TV |
| **Google Cast** | Official Cast SDK (`CC1AD845` Default Receiver) | **No** | Chromecast, Google TV, TCL, Vu, Hisense, Sony |
| **DLNA TV** | SSDP / UPnP SOAP + URL-token HTTP `206` | **No** | Samsung (Tizen), LG (webOS), Sony (BRAVIA), Jio STB |

---

## Highlights

- **Zero-Config Discovery:** Automatic simultaneous discovery across SmartCAST Pro (`_cinecast._tcp`), Google Cast, and DLNA/UPnP — sorted **Last Used → SmartCAST Pro → Google Cast → DLNA TV**.
- **Native Share-Sheet Casting & Pre-Cast Settings:** Share photos & videos straight from Google Photos, Gallery, or any file manager via a floating dark-glass **"Cast to TV"** bottom sheet — or scan an entire folder chronologically with SAF. Configure presets, quality, and auto-rotate right from the main screen before starting a cast.
- **Smooth Remote Controls:** Swipe left/right across single photos, videos, or collage cards to jump slides, pinch-to-zoom, Tap-to-Spotlight collage tiles, and stop cleanly after the final item without auto-looping.
- **On-the-Go Landscape Video Rotation:** Portrait videos stay upright by default, with an optional **Auto-rotate portrait videos** setting (OFF by default) and an always-visible **Landscape / Original** toggle while playing (instant GPU rotation on `:tv`; baked rotation + timestamp resume on Google Cast & DLNA).
- **Adaptive 4K Streaming & Pre-Buffer:** Embedded Ktor HTTP `206 Partial Content` streaming with real LAN throughput benchmarking, Media3 ExoPlayer `15–30s` buffers, live synced Smart Pre-Buffer progress rings, and a Fire TV safe Rolling LRU Disk Cache (`min(1.2 GB, 40% free space)`).
- **Hardware-Aware Video Playback:**
  - On **4K-capable TVs & Fire TV Stick 4K**: streams untouched **4K Direct**.
  - On **1080p-capped Fire TV Sticks** (e.g., `AFTSSS`) or lower-bandwidth TVs: automatically optimizes clips on the phone to smooth **1080p H.264 @ 12 Mbps SDR** (or user-selectable **720p** on Google Cast / DLNA), with HDR→SDR tone-mapping on API 29+.
- **Portrait Collages Everywhere:** Live 60fps GPU collages on `:tv` (`2-up` / `3-up` / ambient blurred single portrait, 6 transitions, Ken Burns, `Clean` / `Scrapbook` / `Borderless`, Tap-to-Spotlight) plus server-rendered `1920×1080` JPEG collages on Google Cast & DLNA.
- **Fire OS 7/8 Ready:** Instant branded splash & animated loading screen, `androidx.tv:tv-material:1.1.0`, `TextureView` rotation handling for vertical videos, 5% overscan-safe margins, `LEANBACK_LAUNCHER` + `LAUNCHER`, and verified **zero Google Play Services** dependencies in `:tv`.

---

## Monorepo Modules

| Module | Description |
| --- | --- |
| `:shared-protocol` | Pure Kotlin DTOs, polymorphic `CastMessage` WebSocket protocol, `SlideshowConfig`, and deterministic `CollageQueueCompiler` (+ unit tests) |
| `:mobile` | Android Material 3 sender, Share-Sheet bottom sheet, Ktor CIO HTTP `206` server, Media3 Transformer optimizer, offline ML Kit face focal analyzer, and live remote |
| `:tv` | 10-foot Jetpack Compose for TV receiver, NSD advertiser, Ktor WebSocket server, adaptive buffer/LRU cache engine, and live GPU collage stage |

---

## Build From Source

Requires JDK 17+ (or Android Studio's bundled JBR) and Android SDK Platform 36.

```bash
./gradlew :shared-protocol:test :tv:verifyNoGooglePlayServices
./gradlew :mobile:assembleRelease :tv:assembleRelease
```

To sign release APKs locally, create a git-ignored `keystore.properties` at the repo root (or set `SMARTCAST_STORE_FILE`, `SMARTCAST_STORE_PASSWORD`, `SMARTCAST_KEY_ALIAS`, and `SMARTCAST_KEY_PASSWORD`).

See [TESTING.md](TESTING.md) for the complete sideloading and 5-point smoke-test checklist.
