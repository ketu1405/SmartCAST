---
name: adaptive-4k-buffering
description: >-
  Eliminates 4K 60fps Wi-Fi playback stutter using mobile `MediaMetadataRetriever`
  bitrate extraction, TV LAN throughput benchmarking, AndroidX Media3 1.11.x
  ExoPlayer custom `LoadControl` buffers, Smart Pre-Buffer mode with synced live
  progress rings, background lookahead photo/video pre-fetching, and a low-storage
  Fire TV Stick safe Rolling LRU Disk Cache. Do not use for NSD discovery, HTTP
  206 server implementation, collage grouping, or UI layout work (use
  `local-cast-protocol`, `cinematic-collage-engine`, `premium-mobile-ux`, or
  `tv-fireos-craft` instead).
---

# Adaptive 4K Buffering & Pre-Fetch Engine

## Scope & Coordinates
- Primary module: `:tv` (`com.smartcast.tv.player`), bitrate extraction in `:mobile` (`com.smartcast.mobile.media`), shared decision DTOs/config in `:shared-protocol`.
- Media stack: AndroidX Media3 `1.11.2` (`media3-exoplayer`, `media3-datasource`, `media3-ui`, `media3-common`), Coil `3.7.0` (photo memory pre-decode).
- Target floor: Smooth 4K 60fps playback on both high-RAM Android TV boxes and constrained 1–1.5 GB RAM / ~1–3 GB free-storage Fire TV Sticks (Fire OS 7/8, API 28+).

## 1. Mobile Video Bitrate & Metadata Extraction
- Before sending `LoadQueueCommand`, extract metadata per video on `Dispatchers.IO` using `MediaMetadataRetriever` (always calling `release()` in `finally` or API 29+ `.use {}`):
  - `METADATA_KEY_BITRATE` (bits per second)
  - `METADATA_KEY_DURATION` (milliseconds)
  - `METADATA_KEY_VIDEO_WIDTH`, `METADATA_KEY_VIDEO_HEIGHT`, `METADATA_KEY_VIDEO_ROTATION`
  - `METADATA_KEY_CAPTURE_FRAMERATE` (when available)
  - `METADATA_KEY_MIMETYPE`
- Compute EXIF/rotation-normalized dimensions: swap width and height when rotation is `90` or `270`.
- **Fallback bitrate calculation** when `METADATA_KEY_BITRATE` is null, zero, or negative:
  `bitrateBps = (fileSizeBytes * 8L * 1000L) / durationMs.coerceAtLeast(1L)`
- Always include both `bitrateBps` and `fileSizeBytes` on every video `QueueItem`.

## 2. TV LAN Throughput Benchmark & EMA Tracking
- Immediately after `CapabilitiesEvent` handshake, TV downloads `GET /benchmark/4194304` (4 MB, `Cache-Control: no-store`) and measures steady-state throughput (discarding TCP connect/TLS handshake time before the first byte arrives).
- Store `measuredThroughputBps` in memory and continuously update it during actual video streams / pre-buffers using an Exponential Moving Average:
  `emaThroughputBps = (0.30 * sampleBps + 0.70 * previousEmaBps).toLong()`
- Ignore samples smaller than 512 KB or shorter than 150 ms so bursty socket reads do not skew the estimate.
- Expose current `measuredThroughputMbps` to the playback HUD badge and diagnostics state.

## 3. Adaptive Playback Decision Engine
For each video `QueueItem`, compute the safety-adjusted bitrate requirement:
`requiredBps = (video.bitrateBps * 1.25).toLong()`

Select one of two modes:

### Path A — Instant Stream (Generous ExoPlayer Buffer)
- **Trigger**: `config.bufferMode == BufferMode.AUTO` AND `measuredThroughputBps >= requiredBps * 1.50` (OR disk storage is below the 250 MB hard floor).
- **ExoPlayer 1.11.x `DefaultLoadControl`**:
  - `minBufferMs = 15_000` (15s minimum ahead)
  - `maxBufferMs = 30_000` (30s maximum ahead)
  - `bufferForPlaybackMs = 2_500`
  - `bufferForPlaybackAfterRebufferMs = 5_000`
  - `setBackBuffer(5_000, retainBackBufferFromKeyframe = true)`
  - `setPrioritizeTimeOverSizeThresholds(false)`
  - `setTargetBufferBytes(targetBytes)` scaled to `ActivityManager.memoryClass`:
    - `<= 192 MB` heap (typical Fire TV Stick 1–1.5 GB RAM): `64 * 1024 * 1024` (64 MB)
    - `> 192 MB` heap (2+ GB RAM devices): `128 * 1024 * 1024` (128 MB)
- If a video experiences 2+ unexpected rebuffers during Instant Stream, halve the effective trust factor for that clip and automatically promote subsequent clips (or retry) in Smart Pre-Buffer Mode.

### Path B — Smart Pre-Buffer Mode (Local Head-Start / Full Clip)
- **Trigger**: `config.bufferMode == BufferMode.PRE_BUFFER_ALWAYS` OR `measuredThroughputBps < requiredBps * 1.50`.
- **Short clip full-download rule**:
  - When `fileSizeBytes <= min(150 MB, cacheCapBytes * 0.40)` AND `durationMs <= 60_000`, download **100%** of the file to local cache before starting playback.
- **Long clip head-start formula**:
  - `headStartRatio = (1.0 - (measuredThroughputBps.toDouble() / requiredBps.coerceAtLeast(1L)) + 0.15).coerceIn(0.20, 0.90)`
  - `headStartBytes = min((fileSizeBytes * headStartRatio).toLong(), (cacheCapBytes * 0.75).toLong())`
  - Use Media3 `SimpleCache` + `CacheDataSource.Factory` so once `headStartBytes` are written, ExoPlayer starts playing instantaneously from disk while the remaining bytes continue streaming seamlessly into the same cache entry.
- **Synced live buffer progress ring**:
  - Emit `BufferProgressEvent(itemId, mode, bufferedBytes, targetBytes, totalBytes, speedMbps, readyToPlay)` at most every **250 ms** (plus immediately on completion / mode change) over WebSocket.
  - Both TV and Mobile render a subtle circular progress ring (`0f..1f` = `bufferedBytes / targetBytes`); never block D-pad or remote Skip/Pause commands while pre-buffering.
  - Immediately cancel the active pre-buffer HTTP job when the user skips, pauses session, or loads a new queue.

## 4. Background Lookahead Pre-Fetching
While the current `SlideGroup` is displaying or playing:
- **Photos (next 3–5 photo slides)**:
  - Compute each upcoming slide's exact target TV slot pixel dimensions (matching `cinematic-collage-engine`) and enqueue Coil `3.7.0` `ImageRequest`s with `MemoryCache.Policy.ENABLED`.
  - Cap Coil TV memory cache at `25%` of available app heap (safe on Fire TV Stick) and `allowHardware(true)` on API 28+ bitmaps that are never pixel-read on CPU.
  - Do not pre-fetch full-resolution originals on TV; always fetch `/photo/{itemId}?w=&h=&q=`.
- **Next video (1 video lookahead)**:
  - While the current photo/collage or video is playing, if the next upcoming slide is a video and `cacheCapBytes > 0`, pre-cache its head-start (or full short clip) on a low-priority coroutine.
  - **Contention guard**: Immediately suspend/cancel background video pre-caching if:
    1. The active video starts rebuffering (`Player.STATE_BUFFERING`),
    2. Available disk cache headroom falls below the incoming clip's head-start, or
    3. The user skips/jumps to a different slide index.

## 5. Rolling LRU Disk Cache (Fire TV Stick Low-Storage Safety)
- Store cached media exclusively in `File(context.cacheDir, "cinecast_video_cache")`.
- **Dynamic cap calculation** (recompute before each pre-buffer and on TV startup):
  - `freeBytes = StatFs(cacheDir.absolutePath).availableBytes`
  - `defaultCapBytes = min(1_200L * 1024 * 1024, (freeBytes * 0.40).toLong())` (max 1.2 GB or 40% of free space, whichever is smaller).
  - Respect optional TV-side user cap override (`min(userCapBytes, defaultCapBytes)`).
- **Hard floor guard**: If `freeBytes < 250L * 1024 * 1024` (250 MB), bypass disk caching entirely, force Instant Stream with conservative `minBufferMs = 10_000`, and surface a subtle non-blocking low-storage notice in TV preferences / `PlaybackStateEvent`.
- **Eviction & lifecycle rules**:
  - Maintain a thread-safe LRU index of cached `itemId` entries with `lastAccessedMs` and `sizeBytes`.
  - Auto-evict watched video clips upon advancing forward (optionally retain **1** most-recently-watched clip only when current cache usage is `< 50%` of `cacheCapBytes` so instant `Previous` rewind stays crisp).
  - Purge **100%** of `cinecast_video_cache` on:
    1. Explicit `StopSessionCommand`,
    2. Disconnect grace-window expiry (60s),
    3. TV app startup orphan sweep, and
    4. User tapping "Purge Cache Now" in TV Preferences.

## Architectural Invariants
- Never hardcode a fixed disk cache size; always bound by `min(1.2 GB, 40% free space)`.
- Never run a concurrent video download that competes with an active rebuffering ExoPlayer stream.
- Never allow `BufferProgressEvent` spam faster than 4 Hz (250 ms throttle) over WebSocket.
- Always release `MediaMetadataRetriever` instances and cancel orphan pre-fetch coroutines on queue change.
- Always use `CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR` so a transient cache write error gracefully falls back to direct HTTP streaming instead of crashing playback.

## Verification Checklist
- [ ] Simulated throttled Wi-Fi (e.g., 18 Mbps link playing 40 Mbps 4K 60fps clip) automatically selects Smart Pre-Buffer Mode and plays smoothly with zero mid-clip stalls after head-start.
- [ ] Fast 5 GHz Wi-Fi (> 1.5x required bitrate) selects Instant Stream with 15–30s buffer ahead.
- [ ] Live buffer progress ring stays visually synced between TV and Mobile without stalling remote controls.
- [ ] Next 3–5 photos render instantaneously on transition with zero spinner flashes.
- [ ] Advancing past a large video evicts older clips and keeps disk usage strictly `<= min(1.2 GB, 40% free space)`.
- [ ] Stopping a session or restarting the TV app leaves `cinecast_video_cache` completely empty.
