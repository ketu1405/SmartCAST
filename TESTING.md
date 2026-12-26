# SmartCAST — Build, Sideload & Smoke-Test Guide

## 1. Build Both Debug APKs

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :mobile:assembleDebug :tv:assembleDebug
```

Outputs:
- Mobile sender/remote: `mobile/build/outputs/apk/debug/mobile-debug.apk`
- TV / Fire TV Stick receiver: `tv/build/outputs/apk/debug/tv-debug.apk`

---

## 2. Install via ADB

### A. Android Phone (`:mobile` over USB)
```bash
adb devices
adb -s <phone-serial> install -r mobile/build/outputs/apk/debug/mobile-debug.apk
```

### B. Fire TV Stick / Android TV (`:tv` over Wi-Fi ADB)
Enable **ADB Debugging** on the TV/Fire TV Stick (Settings → My Fire TV → Developer Options → ADB Debugging), note its IP address, then run:

```bash
adb connect <tv-ip>:5555
adb -s <tv-ip>:5555 install -r tv/build/outputs/apk/debug/tv-debug.apk
adb -s <tv-ip>:5555 shell am start -n com.smartcast.tv/.ui.MainActivity
```

*(Optional — verify zero Google Play Services in `:tv`)*:
```bash
./gradlew :tv:verifyNoGooglePlayServices
```

---

## 3. 5-Point Smoke-Test Checklist

1. **4K 60fps Pre-Buffer Check**
   - Cast a high-bitrate 4K 60fps clip from phone to TV.
   - Verify the TV shows the glassmorphic circular **Pre-Buffer** progress ring when `bitrate > measuredLanBps * 0.85` (or when **Always Pre-Buffer** is enabled in Look & Feel), synced with the phone preview ring, and transitions smoothly to local playback with zero mid-clip stutter.

2. **Share-Sheet Multi-Select Check**
   - Open Google Photos / Gallery, select 10+ photos and 1–2 videos, tap **Share → SmartCAST**.
   - Verify the translucent floating **"Cast to TV"** bottom sheet appears directly over the gallery, displays the accurate media count summary, highlights the **Last Used TV** with a 1-tap **Cast Now** pill, and starts casting immediately with preset pills (`Cinema`, `Album`, `Dynamic`).

3. **3-Up Portrait Collage & Tap-to-Spotlight Check**
   - Cast 3 consecutive 9:16 portraits.
   - Confirm the TV renders a live GPU **3-up triptych** with staggered `150 ms` tile entrances and face-anchored Ken Burns motion.
   - On the mobile remote, tap the middle tile: verify it expands smoothly full-screen on TV (`SPOTLIGHT_TILE`); tap again to restore the 3-up collage (`CLEAR_SPOTLIGHT`).

4. **Screen-Lock Resilience Check**
   - Start a mixed slideshow + video cast, then lock the phone screen for 3–5 minutes.
   - Verify `CastServerService` keeps streaming via `WifiLock` with zero playback interruption and that the persistent notification's **Play/Pause**, **Next**, and **Stop** controls work immediately.

5. **Fire TV Stick Cache Cleanup Check**
   - Open **TV Settings** (Menu button on Fire Stick remote) while/after playing a 4K video and confirm **Video Cache Cap** stays `<= min(1.2 GB, 40% free space)`.
   - Stop the session from the phone (or wait past the 60s reconnect grace window) and confirm `Cache: 0 MB` on the Ambient Idle screen and that `cinecast_video_cache` is purged cleanly.
