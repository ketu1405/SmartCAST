---
name: premium-mobile-ux
description: >-
  Designs and implements the `:mobile` dark-cinema Material 3 sender and remote
  control app featuring deep obsidian `#0B0D12` surfaces, dynamic media accent
  colors, native Android Share-Sheet bottom-sheet casting (`ACTION_SEND` /
  `ACTION_SEND_MULTIPLE`), SAF "Cast Folder" picker (`ACTION_OPEN_DOCUMENT_TREE`),
  zero-setup 1-tap reconnect, 3 Mood Presets (`Cinema`, `Album`, `Dynamic`), a
  live-synced Quick Controls drawer persisted in DataStore, and interactive
  Tap-to-Spotlight collage controls. Do not use for TV 10-foot UI, Fire OS D-pad
  navigation, Ktor HTTP/WebSocket protocol internals, or ExoPlayer buffering
  logic (use `tv-fireos-craft`, `local-cast-protocol`, or `adaptive-4k-buffering`
  instead).
---

# Premium Mobile UX (`:mobile`)

## 1. Dark-Cinema Material 3 Design System
- **Canvas & Surfaces**:
  - Primary canvas: deep obsidian `#0B0D12` (true dark cinema feel, OLED-friendly).
  - Glass card / sheet surface: `#161A23` at `78%–86%` alpha with subtle `1.dp` hairline border (`Color.White.copy(alpha = 0.08f)`).
  - Text hierarchy: primary `#F4F6FA`, secondary `#9CA3B5`, muted `#646D82`.
  - Default accent before media loads: cinematic warm amber/indigo (`#7C9CFF`); dynamically shift to the vibrant swatch extracted from the active slide thumbnail using `androidx.palette:palette-ktx:1.0.0`, animated smoothly via `animateColorAsState` (`500 ms` tween).
- **Layout & Craft**:
  - Call `enableEdgeToEdge()` in both `MainActivity` and `ShareCastActivity`, applying `WindowInsets.systemBars` / `navigationBars` padding properly so controls never clash with gesture bars or cutouts.
  - Apply crisp tactile `LocalHapticFeedback`: `TextHandleMove` / light tick for preset & quick-control chips, `LongPress` / confirm bump for Tap-to-Spotlight and Play/Pause, subtle double feedback on TV connect/disconnect.
  - Respect Android font scaling and touch target minimums (`48.dp`).

## 2. Native Share-Sheet & SAF "Cast Folder" Picker
### Share-Sheet Entry (`ShareCastActivity`)
- Register `<intent-filter>` entries for:
  - `ACTION_SEND` (`image/*`, `video/*`)
  - `ACTION_SEND_MULTIPLE` (`image/*`, `video/*`)
- Theme: `Theme.CineCast.TransparentSheet` (`android:windowIsTranslucent="true"`, `android:windowBackground="@android:color/transparent"`, `android:backgroundDimEnabled="true"`, `launchMode="singleTop"`).
- UX: Renders a sleek dark-glass `ModalBottomSheet` titled **"Cast to TV"** directly over the calling gallery app (e.g., Google Photos, Samsung Gallery, Files) — never hijacks the full screen.
- Displays media count pill (e.g., "14 photos · 2 videos"), discovered TV chips (last-connected TV pinned first with "1-tap Cast"), and active Mood Preset selector.
- Immediately on TV tap: forward all URIs via `ClipData` + `Intent.FLAG_GRANT_READ_URI_PERMISSION` to `CastForegroundService`, transition smoothly to `MainActivity` active remote (or keep lightweight toast/notification if user dismisses), and finish `ShareCastActivity`.

### In-App "Cast Folder" Picker (SAF)
- Launch `ActivityResultContracts.OpenDocumentTree()`.
- Call `contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)`.
- Enumerate supported `image/*` and `video/*` children on `Dispatchers.IO` via `DocumentsContract.buildChildDocumentsUriUsingTree(...)` (faster than repeated `DocumentFile.listFiles()` calls on large folders).
- Sort chronologically by `COLUMN_LAST_MODIFIED` (or EXIF `DateTimeOriginal` when cheaply available), skip hidden/trashed files (`displayName.startsWith(".")`), and emit a clean loading progress bar while preparing metadata.

## 3. Zero-Annoyance Handy Configuration
### Zero Setup Wizard
- **Never show onboarding carousels, login screens, or multi-step setup wizards.**
- App launches directly onto the clean home/cast screen with live `_cinecast._tcp` auto-discovery running immediately.
- Remember the last connected TV (`lastTvId`, `lastTvName`, `lastTvHost`) in Preferences DataStore `1.3.0`; show a prominent **1-tap Reconnect** card at the top whenever that TV is discovered (or graceful pulsing "Searching for TV..." state).

### 3 One-Tap Mood Presets
Define preset definitions in `:shared-protocol` (`MoodPresets.kt`) so defaults never drift:

| Preset | Base Duration | Portrait Collage | Frame Style | Motion | Transitions | Buffer Mode |
| --- | --- | --- | --- | --- | --- | --- |
| **Cinema** | `8s` | `Auto` | `Borderless` | `Cinema` | `Crossfade` | `Auto` |
| **Album** | `5s` | `Auto` | `Scrapbook` | `Subtle` | `Random` (all 6 incl. Polaroid) | `Auto` |
| **Dynamic** | `4s` | `Auto` | `Clean` | `Cinema` | `Random` (all 6) | `Auto` |

Tapping a preset applies all fields atomically over WebSocket, gives haptic confirmation, and highlights the chip. Editing any individual control automatically marks preset as `Custom` (never fights the user).

### Single Swipe-Up "Quick Controls" Drawer
On the active remote screen, expose **one** swipe-up bottom sheet ("Quick Controls") — no deeply nested settings maze — containing live-synced controls:
1. **Slide Duration**: Quick chips `3s`, `5s`, `8s`, `12s` + fine custom slider (`2s`–`30s`, `1s` step).
2. **Portrait Collage**: `Auto`, `Off`.
3. **Frame Style**: `Clean`, `Scrapbook`, `Borderless`.
4. **Motion**: `Off`, `Subtle`, `Cinema`.
5. **Transitions**: `Random`, `Crossfade`, `Custom Picker` (inline expandable multi-select chips for all 6 transitions: Cross-Dissolve, Parallax Slide, Zoom-Through, Blur-Fade, Directional Wipe, Polaroid Card).
6. **Buffer Mode**: `Auto`, `Pre-Buffer Always`.
7. *(Optional secondary toggle)*: Ambient Audio on/off.

### Live Sync & Persistence Contract
- Every control tap or slider settle (`onValueChangeFinished` for sliders; immediate for chips) updates the local `StateFlow`, sends `UpdateConfigCommand(config)` over WebSocket (**live apply with ZERO playback restart**), and persists to Jetpack Preferences DataStore `1.3.0` on `Dispatchers.IO`.
- Never show a "Save" or "Apply" button.

## 4. Interactive "Tap-to-Spotlight" Remote
- The focal card of the Active Remote screen mirrors the TV's exact active `SlideGroup` (using the shared `buildSlideGroups` result from `:shared-protocol`).
- **Collage preview (2-up or 3-up)**: Render the grouped photo tiles side-by-side in crisp rounded thumbnails matching their live aspect ratio and frame style accent.
- **Tap-to-Spotlight**:
  - Tapping a tile fires haptic feedback and sends `SpotlightCommand(slideIndex, tileIndex = idx)`.
  - Highlight the active tile with a glowing dynamic-accent border and subtle `"Spotlight · Tap to restore"` pill; non-selected tiles dim smoothly to `45%` alpha.
  - Tapping the spotlighted tile again (or pressing Back/Restore pill) sends `SpotlightCommand(slideIndex, tileIndex = null)` to restore the full collage and resume countdown.
- **Live Buffer Progress Ring**: Overlay a sleek circular ring + speed readout (e.g., `62% · 28 Mbps`) around the play button/thumbnail whenever `BufferProgressEvent` reports active Smart Pre-Buffer mode.
- **Scrub & Queue strip**: Compact horizontal thumbnail filmstrip at the bottom allowing instant jump-to-slide via `SeekSlideCommand`.

## Architectural Invariants
- Never launch a full-screen blocking activity from Android's Share-Sheet.
- Never require a settings "Save" button or onboarding wizard.
- Never restart ExoPlayer or reload the queue when changing `CastConfig` values (duration, frame style, motion, transitions, collage mode, buffer mode).
- Always render the mobile remote collage preview from the exact same `SlideGroup` model as the TV.
- Never leak `ShareCastActivity` references inside `CastForegroundService`.

## Verification Checklist
- [ ] Sharing 10 photos + 2 videos from Google Photos opens the transparent "Cast to TV" bottom sheet cleanly over the gallery.
- [ ] "Cast Folder" picks a large folder via SAF without ANR and remembers permission after lock screen.
- [ ] Relaunching app skips onboarding, auto-discovers TVs, and shows 1-tap reconnect for the last TV.
- [ ] Toggling `Clean` / `Scrapbook` / `Borderless`, `Motion`, `Duration`, and `Mood Presets` updates the TV live with zero video restart and persists across app kill.
- [ ] Tapping tile 2 of a 3-up collage expands tile 2 full-screen on TV; tapping again smoothly restores the 3-up collage.
