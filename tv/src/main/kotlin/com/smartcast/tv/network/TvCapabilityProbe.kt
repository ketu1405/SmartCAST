package com.smartcast.tv.network

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.StatFs
import android.util.Log
import android.view.WindowManager
import com.smartcast.protocol.CastMessage
import java.net.Inet4Address
import kotlin.math.min
import kotlin.math.roundToInt

data class TvNetworkInfo(
    val wifiBand: String,
    val linkSpeedMbps: Int,
    val isSlow24Ghz: Boolean,
    val ipAddress: String?
)

class TvCapabilityProbe(private val context: Context) {

    fun probeCapabilities(
        deviceId: String,
        tvName: String,
        cacheCapMbOverride: Int
    ): CastMessage.DeviceCapabilities {
        val displayMetrics = readDisplayMetrics()
        val codecSummary = inspectHardwareVideoCodecs()
        val freeBytes = readAvailableCacheBytes()
        val freeStorageMb = (freeBytes / BYTES_PER_MB).coerceAtLeast(0L)
        val autoCapMb = min(1_200L, (freeBytes * 0.40).toLong() / BYTES_PER_MB).coerceAtLeast(0L)
        val effectiveCapMb = when {
            freeBytes < HARD_FLOOR_BYTES -> 0L
            cacheCapMbOverride > 0 -> min(cacheCapMbOverride.toLong(), autoCapMb)
            else -> autoCapMb
        }
        val net = readNetworkInfo()

        return CastMessage.DeviceCapabilities(
            deviceId = deviceId,
            deviceName = tvName,
            model = Build.MODEL.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            screenWidth = displayMetrics.width,
            screenHeight = displayMetrics.height,
            refreshRateHz = displayMetrics.refreshRateHz,
            supportedCodecs = codecSummary.codecs,
            maxVideoWidth = codecSummary.maxWidth,
            maxVideoHeight = codecSummary.maxHeight,
            maxVideoFrameRate = codecSummary.maxFrameRate,
            hdrSupported = codecSummary.hdr10Supported,
            freeStorageMb = freeStorageMb,
            cacheCapMb = effectiveCapMb,
            wifiBand = net.wifiBand,
            wifiLinkSpeedMbps = net.linkSpeedMbps
        )
    }

    @Suppress("DEPRECATION")
    fun readNetworkInfo(): TvNetworkInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
        val ip = activeNetwork?.let { cm.getLinkProperties(it) }
            ?.linkAddresses
            ?.mapNotNull { it.address as? Inet4Address }
            ?.firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress

        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) {
            val downKbps = caps.linkDownstreamBandwidthKbps
            val estMbps = if (downKbps > 0) (downKbps / 1000).coerceAtLeast(100) else 1000
            return TvNetworkInfo(
                wifiBand = "Ethernet",
                linkSpeedMbps = estMbps,
                isSlow24Ghz = false,
                ipAddress = ip
            )
        }

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiInfo = wifiManager?.connectionInfo
        val freq = wifiInfo?.frequency ?: -1
        val linkSpeed = wifiInfo?.linkSpeed?.takeIf { it > 0 } ?: 0
        val band = when {
            freq >= 5925 -> "6 GHz"
            freq >= 4900 -> "5 GHz"
            freq in 2400..2500 -> "2.4 GHz"
            else -> "Wi-Fi"
        }
        val isSlow = band == "2.4 GHz" || (linkSpeed in 1..149)

        return TvNetworkInfo(
            wifiBand = band,
            linkSpeedMbps = linkSpeed,
            isSlow24Ghz = isSlow,
            ipAddress = ip
        )
    }

    fun readAvailableCacheBytes(): Long {
        return runCatching {
            StatFs(context.cacheDir.absolutePath).availableBytes
        }.getOrDefault(0L)
    }

    private fun readDisplayMetrics(): DisplaySummary {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                val mode = context.display?.mode
                return DisplaySummary(
                    width = bounds.width().coerceAtLeast(1280),
                    height = bounds.height().coerceAtLeast(720),
                    refreshRateHz = mode?.refreshRate ?: 60f
                )
            } else {
                @Suppress("DEPRECATION")
                val mode = wm.defaultDisplay?.mode
                if (mode != null) {
                    return DisplaySummary(
                        width = mode.physicalWidth.coerceAtLeast(1280),
                        height = mode.physicalHeight.coerceAtLeast(720),
                        refreshRateHz = mode.refreshRate
                    )
                }
            }
        }
        val dm = context.resources.displayMetrics
        return DisplaySummary(
            width = dm.widthPixels.coerceAtLeast(1280),
            height = dm.heightPixels.coerceAtLeast(720),
            refreshRateHz = 60f
        )
    }

    private fun inspectHardwareVideoCodecs(): CodecSummary {
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val supported = LinkedHashSet<String>()
        var maxWidth = 0
        var maxHeight = 0
        var maxFps = 60
        var hdr10 = false

        val interestingMimes = setOf("video/avc", "video/hevc", "video/av01")

        for (info in codecList.codecInfos) {
            if (info.isEncoder) continue
            if (!isHardwareDecoder(info)) continue

            for (mime in info.supportedTypes) {
                val lower = mime.lowercase()
                if (lower !in interestingMimes) continue
                val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
                supported += lower

                val videoCaps = caps.videoCapabilities
                if (videoCaps != null) {
                    val supports4k = runCatching { videoCaps.isSizeSupported(3840, 2160) }.getOrDefault(false)
                    val w = if (supports4k) maxOf(videoCaps.supportedWidths.upper, 3840) else videoCaps.supportedWidths.upper
                    // Use getSupportedHeightsFor(w) so swapped-axis upper bounds don't report 1920x1920 on 1080p decoders
                    val h = if (supports4k) {
                        maxOf(
                            runCatching { videoCaps.getSupportedHeightsFor(w).upper }.getOrDefault(2160),
                            2160
                        )
                    } else {
                        runCatching { videoCaps.getSupportedHeightsFor(w).upper }
                            .getOrDefault(videoCaps.supportedHeights.upper)
                    }
                    if (w.toLong() * h.toLong() >= maxWidth.toLong() * maxHeight.toLong()) {
                        maxWidth = w
                        maxHeight = h
                        val fps = runCatching {
                            videoCaps.getSupportedFrameRatesFor(
                                min(w, 3840),
                                min(h, 2160)
                            ).upper.roundToInt()
                        }.getOrDefault(60)
                        maxFps = fps.coerceIn(24, 120)
                    }
                }

                if (lower == "video/hevc") {
                    for (pl in caps.profileLevels) {
                        val isHdr10 = pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                        val isHdr10Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                        if (isHdr10 || isHdr10Plus) {
                            hdr10 = true
                        }
                    }
                }
            }
        }

        if (supported.isEmpty()) {
            supported += "video/avc"
        }
        val finalW = if (maxWidth > 0) maxWidth.coerceAtLeast(1280) else 1920
        val finalH = if (maxHeight > 0) maxHeight.coerceAtLeast(720) else 1080
        Log.i(
            "TvCapabilityProbe",
            "Hardware decoders: codecs=$supported max=${finalW}x${finalH}@${maxFps}fps hdr10=$hdr10"
        )

        return CodecSummary(
            codecs = supported.toList(),
            maxWidth = finalW,
            maxHeight = finalH,
            maxFrameRate = maxFps,
            hdr10Supported = hdr10
        )
    }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            !info.isSoftwareOnly
        } else {
            val lower = info.name.lowercase()
            !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
        }
    }

    private data class DisplaySummary(val width: Int, val height: Int, val refreshRateHz: Float)

    private data class CodecSummary(
        val codecs: List<String>,
        val maxWidth: Int,
        val maxHeight: Int,
        val maxFrameRate: Int,
        val hdr10Supported: Boolean
    )

    companion object {
        const val BYTES_PER_MB = 1024L * 1024L
        const val HARD_FLOOR_BYTES = 250L * BYTES_PER_MB
    }
}
