---
name: local-cast-protocol
description: >-
  Implements the SmartCAST LAN transport layer including Android NSD (mDNS)
  `_cinecast._tcp` auto-discovery, Ktor 3.6.x CIO embedded HTTP media server
  with strict HTTP 206 Partial Content Range streaming directly from `content://`
  URIs, bidirectional Ktor WebSocket control channel, TV `MediaCodecList`
  capability handshake, and Android Foreground Service with `WifiLock` and
  `FLAG_GRANT_READ_URI_PERMISSION` persistence. Do not use for ExoPlayer
  buffering math, collage rendering, or Compose UI styling (use
  `adaptive-4k-buffering`, `cinematic-collage-engine`, `premium-mobile-ux`, or
  `tv-fireos-craft` instead).
---

# Local Cast Protocol (`_cinecast._tcp`)

## Scope & Coordinates
- Module ownership: `:shared-protocol` (`com.smartcast.protocol`), `:mobile` (`com.smartcast.mobile`), `:tv` (`com.smartcast.tv`).
- Transport stack: Ktor `3.6.2` CIO (zero Netty/Jetty bloat), `kotlinx.serialization` JSON `1.13.0`, Coroutines `1.11.0`, `minSdk = 28` (Fire OS 7/8 & Android 9+ safe).
- Zero Google Play Services dependencies in `:tv` and `:shared-protocol`.

## Network Topology & Session Lifecycle
- **TV (`:tv`)** registers NSD service type `_cinecast._tcp` and runs a Ktor CIO WebSocket control server at `ws://<tv-ip>:<nsdPort>/ws/control`.
- **Mobile (`:mobile`)** discovers TVs via `NsdManager`, starts an embedded Ktor CIO HTTP media server on an ephemeral port (`http://<phone-ip>:<ephemeralPort>`), and connects to the TV control WebSocket as a client.
- **Session security**: On session creation Mobile generates an ephemeral 128-bit `sessionToken` sent inside `HelloCommand`. TV attaches it via `X-CineCast-Token` header or `?token=` query param on every media/photo/benchmark HTTP request. Reject missing/mismatched tokens with `401 Unauthorized` while rejecting non-RFC1918 peer IPs (`403 Forbidden`).

```text
Mobile (:mobile)                              TV (:tv)
  |  <-- mDNS _cinecast._tcp (+ TXT) --         |  (NsdManager.registerService)
  |  --- WS /ws/control (HelloCommand) -->      |  (Ktor CIO WS Server)
  |  <-- CapabilitiesEvent (MediaCodecList) --- |
  |  <-- HTTP GET /benchmark/4194304 ---------- |  (Ktor CIO HTTP Server)
  |  <-- HTTP GET /media/{id} (Range: bytes=) - |  (206 Partial Content)
  |  <-- HTTP GET /photo/{id}?w=&h=&q= -------- |  (Downscaled EXIF-correct JPEG)
```

## Android NSD Discovery (`_cinecast._tcp`)
1. **TV registration**:
   - Bind Ktor CIO WebSocket server to port `0` (OS-assigned) first, read the actual bound port, then register `NsdServiceInfo` with `serviceType = "_cinecast._tcp."` and `serviceName = "CineCast-<friendlyName>-<shortId>"`.
   - Set concise TXT records (each `key=value` well under 255 bytes, total < 1 KB): `v=1`, `id=<uuid8>`, `name=<friendlyName>`, `model=<Build.MODEL>`, `maxW=<px>`, `maxH=<px>`, `hevc=<0|1>`, `hdr10=<0|1>`, `freeMb=<mb>`.
   - Acquire `WifiManager.MulticastLock` while NSD registration or discovery is active; release when idle/destroyed.
2. **Mobile discovery & resolution**:
   - On API 34+, prefer `nsdManager.registerServiceInfoCallback(...)` for continuous IP/TXT updates.
   - On API 28–33, `nsdManager.resolveService(...)` is **single-flight** and throws `FAILURE_ALREADY_ACTIVE` if called concurrently. Serialize resolutions through a Kotlin `Mutex` or `Channel` queue with a 5s timeout per service.
   - Filter resolved addresses: prefer non-loopback site-local IPv4 (`Inet4Address && isSiteLocalAddress`); ignore `127.0.0.1` and link-local `fe80::` IPv6 addresses.
   - Deduplicate discovered TVs by TXT `id`, keeping the latest resolved IP/port.

## Embedded Ktor 3.6.x CIO Media Server & HTTP 206 Streaming
Bind to `0.0.0.0:0` inside `CastForegroundService` and advertise the phone's active Wi-Fi IPv4 (`ConnectivityManager.getLinkProperties` preferred over deprecated `WifiInfo.ipAddress`).

### Required Endpoints
| Method & Path | Purpose | Notes |
| --- | --- | --- |
| `HEAD /media/{itemId}` | Probe size, MIME, `Accept-Ranges: bytes` | Fast response without opening full stream |
| `GET /media/{itemId}` | Stream raw video/media from `content://` URI | Strict RFC 9110 Range `206` support |
| `GET /photo/{itemId}?w=&h=&q=` | On-the-fly EXIF-correct downscaled JPEG | Caps decode to target slot pixels (see `cinematic-collage-engine`) |
| `GET /benchmark/{bytes}` | Synthesized pseudo-random byte probe | Clamp `bytes` to `1..16 MB`; `Cache-Control: no-store` |
| `GET /audio/{trackId}` | Optional ambient audio loop | Supports Range `206` for ExoPlayer seeking |

### Strict HTTP `206 Partial Content` Rules
- Resolve `itemId` to a registered `Uri` in memory (never accept raw `content://` strings from query params to prevent arbitrary file read).
- Open the URI directly via `contentResolver.openAssetFileDescriptor(uri, "r")`; **never copy 4K videos to app cache**.
- Determine `totalLength` from `AssetFileDescriptor.length` (fall back to `ParcelFileDescriptor.statSize` if `UNKNOWN_LENGTH`, then `OpenableColumns.SIZE`). Return `500` only if size cannot be determined or descriptor is null.
- Always emit `Accept-Ranges: bytes`, `Content-Type: <mime>`, and `Connection: keep-alive`.
- Parse the `Range` header strictly per RFC 9110:
  - `bytes=start-` -> `[start, total - 1]`
  - `bytes=start-end` -> `[start, min(end, total - 1)]`
  - `bytes=-suffix` -> `[max(0, total - suffix), total - 1]`
  - Reject multi-range, non-`bytes` units, `start >= total`, or `start > end` with `416 Range Not Satisfiable` and header `Content-Range: bytes */$total`.
- When valid `Range` is present:
  - Respond `206 Partial Content` with `Content-Range: bytes $start-$end/$total` and `Content-Length: ${end - start + 1}`.
  - Seek via `FileInputStream(afd.fileDescriptor).channel.position(afd.startOffset + start)`.
  - Stream in **256 KB** chunks on `Dispatchers.IO`, decrementing remaining bytes accurately and closing `afd` in `finally`.
- When no `Range` header is present: respond `200 OK` with `Content-Length: $total`.
- Catch `ClosedWriteChannelException`, `CancellationException`, and client-reset `IOException` silently — ExoPlayer intentionally aborts HTTP sockets on seeks and track skips.

## Bidirectional Ktor WebSocket Control Channel
- Configure `WebSockets` with `pingPeriod = 5.seconds` and `timeout = 15.seconds` for fast dead-peer detection.
- All frames are UTF-8 JSON text encoded with `kotlinx.serialization.json.Json` (`classDiscriminator = "type"`, `ignoreUnknownKeys = true`, `encodeDefaults = true`).
- Use sealed polymorphic hierarchies defined in `:shared-protocol`: `ClientCommand` (Mobile -> TV) and `TvEvent` (TV -> Mobile).
- **Reconnection**: Mobile retries dropped WebSocket connections with exponential backoff (`1s -> 2s -> 4s -> 8s`, capped at `8s`, jitter ±20%) passing the existing `sessionId` in `HelloCommand`.
- TV keeps active playback running for a **60s grace window** on transient socket loss, then sends the current `PlaybackStateEvent` immediately upon reconnect without restarting media.
- Only close playback and purge disk cache on explicit `StopSessionCommand` or after the 60s grace window expires.

## TV Hardware Capability Handshake
Upon receiving `HelloCommand`, TV queries `MediaCodecList(MediaCodecList.REGULAR_CODECS)` (decoder codecs only) and responds with `CapabilitiesEvent`:
- **Hardware filter**: On API 29+ require `!codecInfo.isSoftwareOnly`; on API 28 exclude names starting with `OMX.google.` or `c2.android.` (case-insensitive).
- **MIME probes**: Check `video/hevc` (H.265), `video/avc` (H.264), and HDR10 profiles (`HEVCProfileMain10HDR10` / `HEVCProfileMain10HDR10Plus` inside `codecInfo.getCapabilitiesForType(mime).profileLevels`).
- **Max resolution & frame rate**: Extract maximum supported width, height, and frame rate via `videoCapabilities.supportedWidths`, `supportedHeights`, and `getSupportedFrameRatesFor(w, h)`.
- **Display metrics**: Report `displayWidth`, `displayHeight`, and `refreshRateHz` from `Display.Mode`.
- **Storage & Wi-Fi**: Report `freeStorageMb` via `StatFs(cacheDir.path).availableBytes / (1024 * 1024)`, plus `wifiBand` (`"5 GHz"` / `"2.4 GHz"` / `"Ethernet"` / `"Unknown"`) and `wifiLinkSpeedMbps` via `WifiManager`/`ConnectivityManager`.

## Screen-Lock Survival & URI Permission Persistence
- Run both the Ktor HTTP server and WebSocket client inside `CastForegroundService` (`android:foregroundServiceType="mediaPlayback"` with `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` permissions in manifest).
- Post a low-importance persistent notification with `Pause/Play`, `Next`, and `Stop` `PendingIntent` actions so Android never kills the process when the phone screen locks or the user switches apps.
- Acquire locks strictly while a cast session is active and release them unconditionally in `onDestroy()` / `stopSession()`:
  - `WifiManager.WifiLock`: `WIFI_MODE_FULL_LOW_LATENCY` on API 29+, `WIFI_MODE_FULL_HIGH_PERF` on API 28.
  - `PowerManager.WakeLock`: `PARTIAL_WAKE_LOCK` with a generous renewal/max timeout tied to session lifecycle.
- **URI grant persistence (critical)**:
  - For `ACTION_SEND` / `ACTION_SEND_MULTIPLE`: temporary read grants expire as soon as `ShareCastActivity` finishes! Copy every incoming `Uri` into a `ClipData` attached to the `Intent` launching `CastForegroundService` with `Intent.FLAG_GRANT_READ_URI_PERMISSION`, AND validate readability inside the service immediately.
  - For `ACTION_OPEN_DOCUMENT_TREE` (Cast Folder): call `contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)` so the folder remains readable across lock screens and reboots.

## Architectural Invariants
- Never serialize platform types (`android.net.Uri`, `Bitmap`, `Context`) inside `:shared-protocol`.
- Never copy a video file to local phone storage before serving it over HTTP.
- Never run unserialized `NsdManager.resolveService` calls on API 28–33.
- Never leave `WifiLock`, `WakeLock`, or `MulticastLock` acquired after session stop.
- Never trust client-supplied file paths; only resolve registered opaque `itemId`s.

## Verification Checklist
- [ ] `adb shell` / `curl -I` and `curl -r 0-1023` against `/media/{id}` return `206`, exact `Content-Range`, and `Content-Length: 1024`.
- [ ] Out-of-bounds `Range: bytes=999999999-` returns `416` with `Content-Range: bytes */<total>`.
- [ ] Missing/wrong `X-CineCast-Token` returns `401`.
- [ ] Phone discovers both Android TV and Fire TV Stick `_cinecast._tcp` services reliably without `FAILURE_ALREADY_ACTIVE`.
- [ ] Screen locked for 5+ minutes continues streaming 4K video and accepts Next/Pause/Stop from notification.
- [ ] `ShareCastActivity` finishes immediately after handoff and `CastForegroundService` still reads every shared `content://` URI.
