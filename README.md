# SmartCAST

Zero-lag, 100% local LAN photo & 4K video casting suite built for **Android Phones**, **Android TV / Google TV**, and **Amazon Fire TV Stick** (Fire OS 7/8, API 28+) — with **zero cloud uploads** and **zero Google Play Services** on the TV receiver.

---

## Download APKs

Always points to the latest published release:

| App | Platform | Download |
| --- | --- | --- |
| **SmartCAST Mobile** | Android Phone (Sender & Remote Control) | [Download SmartCAST-Mobile.apk](https://github.com/ketu1405/SmartCAST/releases/latest/download/SmartCAST-Mobile.apk) |
| **SmartCAST TV** | Android TV / Google TV / Fire TV Stick | [Download SmartCAST-TV.apk](https://github.com/ketu1405/SmartCAST/releases/latest/download/SmartCAST-TV.apk) |

Browse all versions on the [Releases page](https://github.com/ketu1405/SmartCAST/releases).

---

## Quick Install

### Android Phone (`SmartCAST-Mobile.apk`)
1. Download `SmartCAST-Mobile.apk` on your phone from the link above.
2. Open the downloaded APK and allow **Install unknown apps** if prompted.

### Fire TV Stick / Android TV / Google TV (`SmartCAST-TV.apk`)

**Option A — Via TV Downloader app**
- Open **Downloader** on your Fire TV Stick / TV and enter:
  `https://github.com/ketu1405/SmartCAST/releases/latest/download/SmartCAST-TV.apk`

**Option B — Via Wi-Fi ADB**
1. Enable **ADB Debugging** on your TV / Fire TV Stick (*Settings → My Fire TV → Developer Options → ADB Debugging*).
2. Run:
   ```bash
   adb connect <tv-ip>:5555
   adb -s <tv-ip>:5555 install -r SmartCAST-TV.apk
   adb -s <tv-ip>:5555 shell am start -n com.smartcast.tv/.ui.MainActivity
   ```

---

## Highlights

- **Zero-Config Discovery:** Automatic mDNS (`_cinecast._tcp`) TV discovery, persistent last-used TV memory, and 1-tap reconnect.
- **Native Share-Sheet Casting:** Share photos & videos straight from Google Photos, Gallery, or any file manager via a floating dark-glass **"Cast to TV"** bottom sheet — or scan an entire folder chronologically with SAF.
- **Adaptive 4K Streaming & Pre-Buffer:** Embedded Ktor HTTP `206 Partial Content` streaming with real LAN throughput benchmarking, Media3 ExoPlayer `15–30s` buffers, live synced Smart Pre-Buffer progress rings, and a Fire TV safe Rolling LRU Disk Cache (`min(1.2 GB, 40% free space)`).
- **Hardware-Aware Video Playback:**
  - On **4K-capable TVs & Fire TV Stick 4K**: streams untouched **4K Direct**.
  - On **1080p-capped Fire TV Sticks** (e.g., `AFTSSS`): automatically optimizes oversized 4K clips on the phone to smooth **1080p H.264 @ 12 Mbps SDR** (with HDR→SDR tone-mapping on API 29+).
- **Live GPU Portrait Collages:** Chronological balanced grouping (`2-up` / `3-up` / ambient blurred single portrait), offline mobile-only ML Kit face focal points, 6 smooth transitions, 3 Mood Presets (`Cinema`, `Album`, `Dynamic`), frame styles (`Clean`, `Scrapbook`, `Borderless`), and **Tap-to-Spotlight**.
- **Fire OS 7/8 Ready:** Built with `androidx.tv:tv-material:1.1.0`, `TextureView` rotation handling for vertical videos, 5% overscan-safe margins, `LEANBACK_LAUNCHER` + `LAUNCHER`, and verified **zero Google Play Services** dependencies in `:tv`.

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
./gradlew :mobile:assembleDebug :tv:assembleDebug
```

See [TESTING.md](TESTING.md) for the complete sideloading and 5-point smoke-test checklist.
