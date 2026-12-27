package com.smartcast.mobile.dlna

import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class DlnaPositionInfo(
    val positionMs: Long,
    val durationMs: Long
)

data class DlnaProtocolHints(
    val supportsMp4: Boolean = true,
    val supportsHevc: Boolean = false,
    val supportsJpeg: Boolean = true
)

/**
 * Lightweight UPnP / DLNA SOAP 1.1 client compatible with Samsung (Tizen), LG (webOS),
 * Sony (BRAVIA), and DLNA-capable Jio Set-Top Boxes.
 */
class DlnaCastClient {

    private val httpClient = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = 6_000L
            connectTimeoutMillis = 3_000L
            socketTimeoutMillis = 5_000L
        }
    }

    suspend fun getProtocolInfo(connectionManagerUrl: String?): DlnaProtocolHints {
        if (connectionManagerUrl.isNullOrBlank()) return DlnaProtocolHints()
        val body = """
            <u:GetProtocolInfo xmlns:u="$NS_CONNECTION_MANAGER" />
        """.trimIndent()
        val xml = sendSoap(
            controlUrl = connectionManagerUrl,
            serviceType = NS_CONNECTION_MANAGER,
            action = "GetProtocolInfo",
            bodyXml = body
        ) ?: return DlnaProtocolHints()

        val lower = xml.lowercase(Locale.ROOT)
        return DlnaProtocolHints(
            supportsMp4 = lower.contains("video/mp4") || lower.contains("avc") || !lower.contains("sink"),
            supportsHevc = lower.contains("hevc") || lower.contains("h265") || lower.contains("h.265"),
            supportsJpeg = lower.contains("image/jpeg") || !lower.contains("sink")
        )
    }

    suspend fun setAvTransportUri(
        controlUrl: String,
        mediaUrl: String,
        title: String,
        mimeType: String,
        isVideo: Boolean,
        durationMs: Long? = null,
        width: Int = 1920,
        height: Int = 1080,
        fileSizeBytes: Long = 0L
    ): Boolean {
        val didl = buildDidlMetadata(
            mediaUrl = mediaUrl,
            title = title,
            mimeType = mimeType,
            isVideo = isVideo,
            durationMs = durationMs,
            width = width,
            height = height,
            fileSizeBytes = fileSizeBytes
        )
        val body = """
            <u:SetAVTransportURI xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
              <CurrentURI>${escapeXml(mediaUrl)}</CurrentURI>
              <CurrentURIMetaData>${escapeXml(didl)}</CurrentURIMetaData>
            </u:SetAVTransportURI>
        """.trimIndent()

        val resp = sendSoap(controlUrl, NS_AV_TRANSPORT, "SetAVTransportURI", body)
        return resp != null
    }

    suspend fun play(controlUrl: String): Boolean {
        val body = """
            <u:Play xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
              <Speed>1</Speed>
            </u:Play>
        """.trimIndent()
        return sendSoap(controlUrl, NS_AV_TRANSPORT, "Play", body) != null
    }

    suspend fun pause(controlUrl: String): Boolean {
        val body = """
            <u:Pause xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
            </u:Pause>
        """.trimIndent()
        return sendSoap(controlUrl, NS_AV_TRANSPORT, "Pause", body) != null
    }

    suspend fun stop(controlUrl: String): Boolean {
        val body = """
            <u:Stop xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
            </u:Stop>
        """.trimIndent()
        return sendSoap(controlUrl, NS_AV_TRANSPORT, "Stop", body) != null
    }

    suspend fun seek(controlUrl: String, positionMs: Long): Boolean {
        val formatted = formatTime(positionMs)
        val body = """
            <u:Seek xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
              <Unit>REL_TIME</Unit>
              <Target>$formatted</Target>
            </u:Seek>
        """.trimIndent()
        return sendSoap(controlUrl, NS_AV_TRANSPORT, "Seek", body) != null
    }

    suspend fun getTransportState(controlUrl: String): String? {
        val body = """
            <u:GetTransportInfo xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
            </u:GetTransportInfo>
        """.trimIndent()
        val xml = sendSoap(controlUrl, NS_AV_TRANSPORT, "GetTransportInfo", body) ?: return null
        return extractTag(xml, "CurrentTransportState")
    }

    suspend fun getPositionInfo(controlUrl: String): DlnaPositionInfo? {
        val body = """
            <u:GetPositionInfo xmlns:u="$NS_AV_TRANSPORT">
              <InstanceID>0</InstanceID>
            </u:GetPositionInfo>
        """.trimIndent()
        val xml = sendSoap(controlUrl, NS_AV_TRANSPORT, "GetPositionInfo", body) ?: return null
        val relTime = extractTag(xml, "RelTime") ?: "00:00:00"
        val trackDur = extractTag(xml, "TrackDuration") ?: "00:00:00"
        return DlnaPositionInfo(
            positionMs = parseTimeMs(relTime),
            durationMs = parseTimeMs(trackDur)
        )
    }

    private suspend fun sendSoap(
        controlUrl: String,
        serviceType: String,
        action: String,
        bodyXml: String
    ): String? = withContext(Dispatchers.IO) {
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                $bodyXml
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        runCatching {
            val response = httpClient.post(controlUrl) {
                contentType(ContentType.Text.Xml.withParameter("charset", "utf-8"))
                header("SOAPACTION", "\"$serviceType#$action\"")
                setBody(envelope)
            }
            val text = response.bodyAsText()
            if (response.status.value in 200..299) {
                text
            } else {
                Log.w(TAG, "SOAP $action HTTP ${response.status.value} on $controlUrl")
                null
            }
        }.onFailure { err ->
            Log.d(TAG, "SOAP $action failed: ${err.message}")
        }.getOrNull()
    }

    private fun buildDidlMetadata(
        mediaUrl: String,
        title: String,
        mimeType: String,
        isVideo: Boolean,
        durationMs: Long?,
        width: Int,
        height: Int,
        fileSizeBytes: Long
    ): String {
        val upnpClass = if (isVideo) "object.item.videoItem" else "object.item.imageItem.photo"
        val dlnaProfile = if (isVideo) {
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        } else {
            "DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000"
        }
        val attrs = buildString {
            append("protocolInfo=\"http-get:*:$mimeType:$dlnaProfile\"")
            if (width > 0 && height > 0) append(" resolution=\"${width}x$height\"")
            if (fileSizeBytes > 0L) append(" size=\"$fileSizeBytes\"")
            if (isVideo && durationMs != null && durationMs > 0L) {
                append(" duration=\"${formatTime(durationMs)}\"")
            }
        }
        return """
            <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
              <item id="0" parentID="-1" restricted="1">
                <dc:title>${escapeXml(title)}</dc:title>
                <upnp:class>$upnpClass</upnp:class>
                <res $attrs>${escapeXml(mediaUrl)}</res>
              </item>
            </DIDL-Lite>
        """.trimIndent()
    }

    private fun extractTag(xml: String, tagName: String): String? {
        val regex = Regex("<(?:\\w+:)?$tagName[^>]*>(.*?)</(?:\\w+:)?$tagName>", RegexOption.DOT_MATCHES_ALL)
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun parseTimeMs(raw: String): Long {
        if (raw.isBlank() || raw.equals("NOT_IMPLEMENTED", true)) return 0L
        val parts = raw.substringBefore('.').split(":")
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].toLongOrNull() ?: return 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L
    }

    private fun escapeXml(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    fun close() {
        runCatching { httpClient.close() }
    }

    private companion object {
        const val TAG = "DlnaCastClient"
        const val NS_AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val NS_CONNECTION_MANAGER = "urn:schemas-upnp-org:service:ConnectionManager:1"
    }
}
