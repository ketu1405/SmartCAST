---
name: cinematic-collage-engine
description: >-
  Builds live GPU-rendered portrait collages and cinematic slideshows on the TV
  using deterministic chronological balanced grouping, smart aspect-ratio slot
  fitting, mobile-only offline ML Kit Face Detection focal points, on-the-fly
  photo downscaling, Fire OS 7/8 safe `Modifier.graphicsLayer` Ken Burns motion,
  curated transitions, and dual-layer ExoPlayer photo-to-video crossfades with
  ambient audio ducking. Do not use for HTTP server range streaming, ExoPlayer
  buffering caps, mobile Share-Sheet UI, or TV D-pad focus rules (use
  `local-cast-protocol`, `adaptive-4k-buffering`, `premium-mobile-ux`, or
  `tv-fireos-craft` instead).
---

# Cinematic Collage & Transition Engine

## Core Architectural Invariant
**Never pre-stitch flat collage JPEGs on the phone.** Send individual downscaled tile images and let the TV GPU compose each 2-up / 3-up layout live. This guarantees:
- Independent face-aware Ken Burns pan/zoom per tile,
- Staggered per-tile entrance animations,
- Instant Tap-to-Spotlight expansion to full screen, and
- Zero-transfer live Frame Style switching (`Clean`, `Scrapbook`, `Borderless`).

## 1. Chronological Balanced Portrait Grouper (`:shared-protocol`)
Place a pure deterministic function `buildSlideGroups(items: List<QueueItem>, collageMode: PortraitCollageMode): List<SlideGroup>` inside `:shared-protocol` so `:mobile` and `:tv` always agree 1:1 on slide indices, group layouts, and tile ordering.

- **EXIF-normalized aspect ratio**: `aspectRatio = displayWidth.toFloat() / displayHeight.toFloat()` (after applying 90°/270° rotation).
- **Classification**:
  - `Portrait`: `mediaType == IMAGE && aspectRatio < 0.95f`
  - `Landscape/Square`: `mediaType == IMAGE && aspectRatio >= 0.95f`
  - `Video`: `mediaType == VIDEO`
- **Run boundaries**: Videos and landscape/square photos always flush (close) any pending portrait run before emitting themselves as `SingleVideo` or `SinglePhoto`.
- **When `collageMode == OFF`**: Every portrait emits as `SinglePortraitBackdrop` (Ambient Blur Backdrop).
- **When `collageMode == AUTO`**: Partition each contiguous portrait run without reordering and **never leave a stranded trailing `1` for any run of length `>= 2`**:
  - `1 -> [1]` (`SinglePortraitBackdrop`)
  - `2 -> [2]` (2-up side-by-side)
  - `3 -> [3]` (3-up triptych)
  - `4 -> [2, 2]`
  - `5 -> [3, 2]`
  - `N > 5`: compute mean aspect ratio of the run to pick preferred chunk size:
    - **Tall portraits (`meanAr <= 0.65`, e.g. 9:16)**: prefer 3-up triptych (`6 -> [3, 3]`, `7 -> [3, 2, 2]`, `8 -> [3, 3, 2]`, `9 -> [3, 3, 3]`).
    - **Classic portraits (`meanAr in 0.66..0.94`, e.g. 3:4)**: prefer 2-up side-by-side (`6 -> [2, 2, 2]`, `7 -> [3, 2, 2]`, `8 -> [2, 2, 2, 2]`).
    - General formula: while remaining `r > 0`: if `r == 4` emit `2, 2`; if `r == 2` emit `2`; if `r == 5` emit `3, 2`; if `r == 3` emit `3`; else emit preferred chunk (`3` or `2`).
- **Aspect-ratio smart fit**:
  - 9:16 portraits (`ar <= 0.65`) slot cleanly into 3-up triptych (~640×1080 on 1080p) with minimal crop.
  - 3:4 portraits (`ar in 0.66..0.94`) prefer 2-up side-by-side (~960×1080 on 1080p); if paired into a 3-up slot, apply face-focal-point smart crop so heads/faces stay inside the visible window.

## 2. Mobile-Only Offline Face Focal Points & Downscaling
- **Zero ML / GMS on TV**: `:tv` MUST have zero ML Kit or Play Services dependencies.
- **Mobile offline analyzer**: Use bundled `com.google.mlkit:face-detection:16.1.7` (`PERFORMANCE_MODE_FAST`, no landmarks/contours/classification needed) on a small proxy bitmap (`<= 480 px` longest edge, EXIF rotated).
  - Compute normalized `FocalPoint(x, y)` in `[0f..1f]` as the bounding-box area-weighted centroid of all detected faces.
  - Default fallback when no face is found or detection times out (> 400 ms): `FocalPoint(0.50f, 0.38f)` (rule-of-thirds upper center bias prevents chopping heads).
  - Cache computed focal points in memory keyed by `uri + lastModified` so repeat casts are instant.
  - Send queue immediately if needed and allow progressive focal-point updates if a large folder contains 100+ photos (run detection on a bounded pool of 2 workers).
- **On-the-fly mobile downscaling (`GET /photo/{itemId}?w=&h=&q=`)**:
  - TV calculates target slot pixels × `1.15f` (headroom for Ken Burns zoom) and clamps to display bounds (e.g., 1080p TV: full slide ~2208×1242, 2-up tile ~1104×1242, 3-up tile ~736×1242; 4K UI capped at 1920×1080 decode on low-RAM Fire Sticks unless user raises it).
  - Decode on Mobile with `ImageDecoder` (API 28+, handles EXIF orientation automatically) using `setTargetSize(targetW, targetH)` and `ALLOCATOR_SOFTWARE` before compressing to JPEG (`q = 82..88` default, `85` balanced).
  - This prevents multi-megabyte 12–50 MP camera originals from causing Fire TV Stick `OutOfMemoryError` crashes and cuts Wi-Fi transfer time by ~10×.

## 3. Fire OS 7/8 Safe GPU Motion & Ambient Blur Backdrop
- **Compatibility guard**: Fire OS 7 is API 28 and Fire OS 8 is API 29–30. **Do NOT use Android 13+ AGSL (`RuntimeShader`) or rely solely on API 31+ `Modifier.blur` / `RenderEffect`.**
- **Ambient Blur Backdrop** (for `SinglePortraitBackdrop` and `BLUR_FADE` transitions):
  - Downscale a copy of the photo bitmap to `64×36` (landscape) or `48×48`, run a fast 2-pass pure-Kotlin separable box blur (radius 3–4, < 1 ms on CPU), and draw stretched edge-to-edge with GPU bilinear filtering + a subtle dark radial vignette scrim (`#080A0F` at 45–65% alpha).
  - Works identically at 60fps on API 28 Fire TV Sticks and modern Android TVs.
- **Zero-recomposition GPU animation**:
  - Drive all per-frame Ken Burns scale/translation, staggered tile entry, and slide transitions inside lambda `Modifier.graphicsLayer { ... }` reading `Animatable.value` / `State.value` exclusively inside the graphics/draw phase.
  - Anchor Ken Burns pan/zoom mathematically to `FocalPoint(x, y)` so the zoomed crop stays clamped within image bounds (never exposing black gaps around edges) and drifts gently across `scale 1.00f <-> 1.12f` (`SUBTLE`: `1.05f`, `CINEMA`: `1.12f`, `OFF`: `1.00f`).
  - Stagger collage tile entrances by **90 ms** per tile with gentle spring/ease-out overshoot tailored to the active `FrameStyle`:
    - `Clean`: crisp thin `10.dp` rounded corners, subtle `6.dp` dark gutter, soft elevation shadow.
    - `Scrapbook`: warm off-white polaroid border (`12.dp` sides/top, `28.dp` bottom), tiny deterministic tilt (`-2.5°..+2.5°` seeded by `itemId.hashCode()`), deeper shadow.
    - `Borderless`: edge-to-edge flush tiles with razor `2.dp` obsidian divider.

## 4. Curated Transitions & Auto-Extended Duration
Implement 6 GPU-friendly transitions using `graphicsLayer`, `alpha`, `translation`, `scale`, `rotationZ`, and `clip` (`GenericShape` / `Rect` clip for wipes):
1. `CROSS_DISSOLVE` — smooth eased alpha crossfade.
2. `PARALLAX_SLIDE` — incoming slides over outgoing moving at 0.35× parallax speed.
3. `ZOOM_THROUGH` — outgoing scales `1.0 -> 1.18` fading out; incoming scales `0.90 -> 1.0` fading in.
4. `BLUR_FADE` — blends through pre-blurred proxy bitmap + opacity envelope (API 28 safe).
5. `DIRECTIONAL_WIPE` — soft clipped edge sweep left/right/up/down.
6. `POLAROID_CARD` — incoming drops and settles with slight card rotation and shadow onto outgoing.

- When `TransitionMode.RANDOM`, select from the enabled transition set while **never repeating the same transition twice in a row**.
- **Auto-extended duration** for multi-photo slides (applied on top of user's base `slideDurationMs`):
  - Single photo / single portrait: `1.00×`
  - 2-up collage: `1.35×`
  - 3-up collage: `1.65×`
- When **Tap-to-Spotlight** is active on a collage tile: pause the slide timer, smoothly animate the selected tile (`graphicsLayer` scale/translation) to full-screen framed view with blurred siblings fading to 15% alpha; tapping again reverses the spring back to the collage and resumes the remaining timer.

## 5. Dual-Layer ExoPlayer Pre-Roll & Ambient Audio Ducking
- Keep a persistent secondary video layer underneath/above the Compose photo stage (`alpha = 0f` when idle).
- **Pre-roll window**: When the next `SlideGroup` is `SingleVideo`, begin preparing ExoPlayer (`prepare()`, `playWhenReady = false`) **2–3 seconds** before the current photo slide finishes (respecting `adaptive-4k-buffering` decision).
- **Seamless handoff**: When the photo slide completes (and video is `STATE_READY` or head-start satisfied), call `play()`, crossfade video layer `alpha 0f -> 1f` over **500 ms**, then dispose/reset the outgoing photo slide layer.
- **Ambient audio ducking**: If optional background ambient audio is enabled, smoothly ramp its ExoPlayer volume from `1.0f -> 0.15f` over 400 ms when entering a video slide (or `0.0f` if video has loud audio and user prefers mute-during-video), then ramp back to `1.0f` over 600 ms when returning to photos.

## Architectural Invariants
- Never pre-stitch collages on `:mobile`; never add ML Kit to `:tv`.
- Never use `RuntimeShader` (AGSL) or require API 31+ blur APIs.
- Never allow `Ken Burns` translation to expose empty/black margins inside a tile frame.
- Always compute `SlideGroup` partitioning via the shared pure-Kotlin function in `:shared-protocol`.
- Always read `Animatable.value` inside `graphicsLayer { }` to avoid per-frame Compose recomposition.

## Verification Checklist
- [ ] Unit tests in `:shared-protocol` verify `1->[1]`, `2->[2]`, `3->[3]`, `4->[2,2]`, `5->[3,2]`, `6` (9:16->`[3,3]`, 3:4->`[2,2,2]`), video/landscape boundaries, and `OFF` mode.
- [ ] Mobile serves downscaled EXIF-correct JPEGs without OOM on Fire TV Stick even for 50 MP source photos.
- [ ] Faces stay centered inside 3-up smart crops and Ken Burns zoom frames.
- [ ] All 6 transitions and Ambient Blur Backdrop run smoothly on API 28 (Fire OS 7) without crashes or shader errors.
- [ ] Photo-to-video transition crossfades cleanly with pre-rolled ExoPlayer and smooth ambient audio ducking.
