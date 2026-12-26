---
name: tv-fireos-craft
description: >-
  Builds the `:tv` 10-foot Jetpack Compose for TV receiver app using
  `androidx.tv:tv-material:1.1.0` and standard `androidx.compose.foundation.lazy`
  layouts compatible with both Android TV / Google TV and Amazon Fire TV Stick
  (Fire OS 7/8, API 28+), enforcing strict D-pad focus choreography, 5%
  overscan-safe margins, zero Google Play Services dependencies, lean universal
  sideloadable APK packaging, Ambient Idle screen, and auto-hiding playback HUD.
  Do not use for mobile Material 3 screens, Share-Sheet intents, ML Kit face
  detection, or Ktor HTTP server implementation (use `premium-mobile-ux`,
  `cinematic-collage-engine`, or `local-cast-protocol` instead).
---

# TV & Fire OS Craft (`:tv`)

## 1. Compose for TV (`tv-material:1.1.0`) API Rules
- Use `androidx.tv:tv-material:1.1.0` for TV interactive controls (`Surface`, `Button`, `IconButton`, `ListItem`, `FilterChip`, `MaterialTheme`).
- **NEVER use deprecated `androidx.tv:tv-foundation` or `TvLazyRow` / `TvLazyColumn` / `TvLazyVerticalGrid`.** Always use standard `androidx.compose.foundation.lazy.LazyRow`, `LazyColumn`, and `LazyVerticalGrid`.
- **Always use named `headlineContent = { ... }`** on `androidx.tv.material3.ListItem` (plus `supportingContent`, `leadingContent`, `trailingContent`). Do not pass positional content lambdas.
- Follow `tv-material:1.1.0` API updates:
  - Use `onEnter` / `onExit` receiver scope on `FocusProperties` (not deprecated `enter` / `exit` lambdas with `FocusDirection`).
  - Call `cancelFocusChange()` instead of deprecated `cancelFocus()`.
  - Use `android.graphics.Paint` and `Paint.nativePaint` rather than deprecated `NativePaint` / `asFrameworkPaint()`.

## 2. 10-Foot Design, Overscan & D-Pad Focus Choreography
- **5% Overscan-Safe Margins**:
  - Apply safe inset padding (`48.dp` horizontal, `27.dp` vertical on 1080p baseline — proportional 5% viewport inset) to all interactive chrome, HUD, idle text, and preferences drawers.
  - Full-bleed backgrounds, video, and collage canvas intentionally extend edge-to-edge behind the overscan margin.
  - Provide an overscan margin toggle (`5% Safe` vs `0% Edge-to-Edge`) in TV Preferences.
- **10-Foot Typography & Contrast**:
  - Hero idle device name: `42.sp`–`48.sp` Medium/SemiBold.
  - Primary control labels & HUD titles: `20.sp`–`24.sp`.
  - Secondary metadata (Wi-Fi speed, slide counter, bitrate): minimum `16.sp` (never tiny `< 14.sp` mobile text).
  - Background palette: deep cinema gradient `#080A0F` -> `#101521` to prevent harsh glow in dark living rooms and avoid OLED burn-in via gentle slow gradient drift.
- **Deterministic D-Pad Focus**:
  - Request initial focus with `FocusRequester` inside `LaunchedEffect(Unit)` (wrapped carefully once view is laid out) on every screen and modal drawer.
  - Use `Modifier.focusRestorer()` on horizontal/vertical lists so pressing Back or returning from a drawer restores the last focused item.
  - Make focus unmistakably legible from 10 feet: luminous border glow + `1.04f` subtle focus scale + elevated contrast.
  - **Zero focus traps**: verify `DPAD_UP/DOWN/LEFT/RIGHT` can reach every control and `BACK` always dismisses HUD/drawers before exiting the app.
  - **Hardware remote key mapping**:
    - `KEYCODE_MEDIA_PLAY_PAUSE` / `KEYCODE_DPAD_CENTER` (when HUD hidden): toggle play/pause (or wake HUD).
    - `KEYCODE_DPAD_LEFT` / `KEYCODE_MEDIA_PREVIOUS`: previous slide (when HUD hidden or on video seek action).
    - `KEYCODE_DPAD_RIGHT` / `KEYCODE_MEDIA_NEXT`: next slide.
    - `KEYCODE_MENU`: toggle TV Preferences drawer (also accessible via on-screen focusable pill for remotes without Menu).
    - `KEYCODE_BACK`: exit Spotlight -> close Preferences drawer -> hide HUD -> exit app.

## 3. Zero Google Play Services & Lean Fire OS APK Packaging
- **Single universal APK** targeting both Android TV / Google TV and Amazon Fire TV Stick (Fire OS 7 = API 28, Fire OS 8 = API 29–30).
- **Hard ban on Google Play Services**: `:tv/build.gradle.kts` MUST NEVER declare or transitively pull `com.google.android.gms:*`, `com.google.firebase:*`, or `com.google.mlkit:*`. Enforce with a Gradle verification task checking `releaseRuntimeClasspath` artifacts.
- **Required `AndroidManifest.xml` declarations**:
  - `<uses-feature android:name="android.software.leanback" android:required="false" />` (so Fire TV & standard launchers accept it).
  - `<uses-feature android:name="android.hardware.touchscreen" android:required="false" />`.
  - Main activity declares **both** `android.intent.category.LEANBACK_LAUNCHER` and `android.intent.category.LAUNCHER` plus `android:banner="@drawable/tv_banner"` (`320×180` drawable).
  - Permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `WAKE_LOCK`. Do **NOT** request `ACCESS_FINE_LOCATION` or storage read permissions.
  - `android:screenOrientation="landscape"`, `android:keepScreenOn="true"` on the active window (`WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON`) while playing or on Ambient Idle (release when user leaves app).
  - `android:usesCleartextTraffic="true"` restricted via `network_security_config.xml` if desired (required for local LAN `http://<phone-ip>:<port>` media streaming).
- **Lean sideloadable release build**:
  - Enable R8 minification (`isMinifyEnabled = true`, `isShrinkResources = true`) with keep rules for `kotlinx.serialization` DTOs and Ktor CIO.
  - Produce a clean universal APK installable via `adb install -r tv-release.apk` (avoid forcing ABI splits unless explicitly requested, keeping Fire Stick `armeabi-v7a` + `arm64-v8a` both working in one APK).

## 4. Minimalist Ambient Idle Screen
- Keep visually calm and clutter-free (no scrolling ads, no dense technical dumps):
  - Softly drifting dark cinema radial gradient background.
  - Subtle geometric CineCast mark + friendly TV device name (e.g., `Living Room TV`).
  - Gentle breathing status pulse (`"Ready to Cast"`).
  - Compact network quality pill showing Wi-Fi band (`5 GHz` / `2.4 GHz` / `Ethernet`) and link speed (`866 Mbps`) — read API 28+ safely from `WifiManager.connectionInfo` (`frequency >= 4900` -> `5 GHz`, `>= 5925` -> `6 GHz`, else `2.4 GHz`; `linkSpeed` in Mbps) and `ConnectivityManager` capabilities for Ethernet.
  - Subtle bottom/top-right focusable `"Preferences"` pill hinting `"Press Menu for TV Settings"`.
- **TV-Side Preferences Drawer** (persisted in Preferences DataStore `1.3.0`):
  - Friendly TV device name override (updates NSD advertisement live).
  - Live Disk Cache Usage meter (`XX MB / YY MB cap`) + one-tap **`Purge Cache Now`** button.
  - Max Cache Cap selector (`Auto`, `512 MB`, `1 GB`).
  - Max Photo Decode Resolution (`Auto`, `1080p Safe`, `4K` — `1080p Safe` recommended for 1 GB Fire Sticks).
  - Overscan Safe Margin toggle (`5% Safe` / `Off`).
  - Ambient Audio toggle (default `Off` until user supplies/enables).

## 5. Auto-Hiding Playback HUD
- **Hidden by default** while photos, collages, or videos play — pure cinema edge-to-edge canvas.
- **Wake**: Any D-pad press, Menu, or Play/Pause wakes the translucent glass bottom/top HUD overlay.
- **Contents**:
  - Top bar: slide counter (`4 / 28`), media title/date, compact status badge (`Pre-Buffer 74%`, `Instant · 68 Mbps`, or `Spotlight`).
  - Bottom bar: focusable `Prev`, `Play / Pause`, `Next`, `Spotlight` (visible on 2-up/3-up collages), and thin scrub/countdown progress bar.
- **Auto-hide**: Dismiss automatically after **4 seconds** of no D-pad input (pause auto-hide while focus is moving through TV Preferences drawer or when playback is paused).

## Architectural Invariants
- Never depend on Google Play Services, Firebase, or ML Kit in `:tv`.
- Never use `TvLazy*` components or positional `ListItem` content lambdas.
- Never place interactive controls outside the 5% overscan-safe box when overscan mode is active.
- Always allow `adb install -r` universal sideloading across `armeabi-v7a` and `arm64-v8a` on Fire OS 7/8 and Android TV.
- Always ensure `FLAG_KEEP_SCREEN_ON` prevents screensaver takeover during active playback.

## Verification Checklist
- [ ] `:tv` Gradle classpath check confirms zero `com.google.android.gms`, `firebase`, or `mlkit` artifacts.
- [ ] Zero references to `TvLazyRow`, `TvLazyColumn`, `TvLazyVerticalGrid`, or `tv-foundation` exist in `:tv`.
- [ ] APK installs cleanly via `adb install -r` on both Android TV emulator/device and Fire TV Stick (API 28+).
- [ ] Every button in Ambient Idle, Preferences Drawer, and Playback HUD is reachable and clearly highlighted using only D-pad arrows + Center + Back.
- [ ] Playback HUD auto-hides after 4s and `KEYCODE_BACK` steps cleanly from Spotlight -> Drawer -> HUD -> Exit.
