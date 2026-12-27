package com.smartcast.mobile.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import android.util.Xml
import com.smartcast.mobile.discovery.DiscoveredTv
import com.smartcast.mobile.discovery.TvProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Discovers DLNA / UPnP `MediaRenderer` TVs (Samsung Tizen, LG webOS, Sony Bravia,
 * Jio Set-Top Boxes, Xbox, etc.) via UDP SSDP multicast (`239.255.255.250:1900`).
 * Zero extra libraries required — uses Android's built-in [XmlPullParser].
 */
class SsdpDiscovery(
    context: Context,
    private val scope: CoroutineScope
) {
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val httpClient = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = 4_000L
            connectTimeoutMillis = 2_500L
            socketTimeoutMillis = 3_000L
        }
    }

    private val tvMap = LinkedHashMap<String, DiscoveredTv>()
    private val _discoveredTvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val discoveredTvs: StateFlow<List<DiscoveredTv>> = _discoveredTvs.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var searchJob: Job? = null
    private val fetchedLocations = HashSet<String>()

    fun startDiscovery() {
        stopDiscovery()
        acquireMulticastLock()
        _isSearching.value = true

        searchJob = scope.launch(Dispatchers.IO) {
            val socket = runCatching {
                DatagramSocket().apply {
                    soTimeout = 750
                    reuseAddress = true
                }
            }.getOrNull() ?: run {
                _isSearching.value = false
                releaseMulticastLock()
                return@launch
            }

            try {
                val group = InetAddress.getByName(SSDP_MULTICAST_HOST)
                val queries = listOf(
                    buildMSearch(SEARCH_TARGET_MEDIA_RENDERER),
                    buildMSearch(SEARCH_TARGET_AV_TRANSPORT)
                )

                // Send burst twice for Wi-Fi UDP reliability
                repeat(2) {
                    for (q in queries) {
                        val bytes = q.toByteArray(Charsets.UTF_8)
                        val packet = DatagramPacket(bytes, bytes.size, group, SSDP_PORT)
                        runCatching { socket.send(packet) }
                    }
                    delay(350L)
                }

                val receiveBuf = ByteArray(4096)
                val deadlineMs = System.currentTimeMillis() + LISTEN_WINDOW_MS
                while (System.currentTimeMillis() < deadlineMs) {
                    val packet = DatagramPacket(receiveBuf, receiveBuf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: Throwable) {
                        break
                    }
                    val response = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val location = extractHeader(response, "LOCATION") ?: continue
                    val shouldFetch = synchronized(fetchedLocations) { fetchedLocations.add(location) }
                    if (shouldFetch) {
                        launch {
                            fetchAndRegisterDevice(location)
                        }
                    }
                }
            } finally {
                runCatching { socket.close() }
                _isSearching.value = false
                releaseMulticastLock()
            }
        }
    }

    fun stopDiscovery() {
        searchJob?.cancel()
        searchJob = null
        _isSearching.value = false
        synchronized(fetchedLocations) { fetchedLocations.clear() }
        releaseMulticastLock()
    }

    fun close() {
        stopDiscovery()
        runCatching { httpClient.close() }
    }

    private suspend fun fetchAndRegisterDevice(locationUrl: String) {
        val xml = runCatching { httpClient.get(locationUrl).bodyAsText() }
            .onFailure { Log.d(TAG, "SSDP XML fetch failed for $locationUrl: ${it.message}") }
            .getOrNull() ?: return

        val parsed = runCatching { parseDeviceDescription(locationUrl, xml) }
            .onFailure { Log.d(TAG, "SSDP XML parse failed for $locationUrl: ${it.message}") }
            .getOrNull() ?: return

        val avUrl = parsed.avTransportControlUrl ?: return
        val baseUrl = runCatching { URL(locationUrl) }.getOrNull() ?: return
        val host = baseUrl.host ?: return
        val port = if (baseUrl.port > 0) baseUrl.port else 80
        val id = "dlna_${parsed.udn.ifBlank { "${host}_$port" }}"
        val name = parsed.friendlyName.ifBlank {
            listOf(parsed.manufacturer, parsed.modelName)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { "Smart TV ($host)" }
        }

        // Heuristic: modern 4K Samsung/LG/Sony renderers are detected via manufacturer/model hints;
        // user can always override via Auto / 4K Direct / 1080p / 720p pill.
        val likely4k = listOf("QLED", "OLED", "UHD", "4K", "BRAVIA", "QN", "C1", "C2", "C3", "C4", "G2", "G3")
            .any { token -> parsed.modelName.contains(token, ignoreCase = true) || name.contains(token, ignoreCase = true) }

        val tv = DiscoveredTv(
            id = id,
            name = name,
            model = parsed.modelName,
            host = host,
            port = port,
            maxWidth = if (likely4k) 3840 else 1920,
            maxHeight = if (likely4k) 2160 else 1080,
            supportsHevc = likely4k,
            supportsHdr10 = false,
            freeStorageMb = 0L,
            serviceName = locationUrl,
            protocol = TvProtocol.DLNA,
            manufacturer = parsed.manufacturer,
            avTransportControlUrl = avUrl,
            renderingControlUrl = parsed.renderingControlUrl,
            connectionManagerUrl = parsed.connectionManagerUrl
        )

        synchronized(this) {
            tvMap[id] = tv
            _discoveredTvs.value = tvMap.values.toList()
        }
        Log.i(TAG, "Discovered DLNA TV: ${tv.name} (${tv.manufacturer} ${tv.model}) @ $avUrl")
    }

    private fun parseDeviceDescription(locationUrl: String, xml: String): ParsedDlnaDevice {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        var urlBase = ""
        var friendlyName = ""
        var manufacturer = ""
        var modelName = ""
        var udn = ""

        var inService = false
        var currentServiceType = ""
        var currentControlUrl = ""
        var avTransportUrl: String? = null
        var renderingControlUrl: String? = null
        var connectionManagerUrl: String? = null

        var currentTag = ""
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name.substringAfter(':').lowercase()
                    if (currentTag == "service") {
                        inService = true
                        currentServiceType = ""
                        currentControlUrl = ""
                    }
                }

                XmlPullParser.TEXT -> {
                    val value = parser.text?.trim().orEmpty()
                    if (value.isNotEmpty()) {
                        if (inService) {
                            when (currentTag) {
                                "servicetype" -> currentServiceType = value
                                "controlurl" -> currentControlUrl = value
                            }
                        } else {
                            when (currentTag) {
                                "urlbase" -> if (urlBase.isEmpty()) urlBase = value
                                "friendlyname" -> if (friendlyName.isEmpty()) friendlyName = value
                                "manufacturer" -> if (manufacturer.isEmpty()) manufacturer = value
                                "modelname" -> if (modelName.isEmpty()) modelName = value
                                "udn" -> if (udn.isEmpty()) udn = value.removePrefix("uuid:")
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val endTag = parser.name.substringAfter(':').lowercase()
                    if (endTag == "service") {
                        if (currentControlUrl.isNotBlank()) {
                            val resolved = resolveUrl(urlBase.ifBlank { locationUrl }, currentControlUrl)
                            when {
                                currentServiceType.contains("AVTransport", ignoreCase = true) ->
                                    if (avTransportUrl == null) avTransportUrl = resolved
                                currentServiceType.contains("RenderingControl", ignoreCase = true) ->
                                    if (renderingControlUrl == null) renderingControlUrl = resolved
                                currentServiceType.contains("ConnectionManager", ignoreCase = true) ->
                                    if (connectionManagerUrl == null) connectionManagerUrl = resolved
                            }
                        }
                        inService = false
                    }
                    currentTag = ""
                }
            }
            eventType = parser.next()
        }

        return ParsedDlnaDevice(
            udn = udn,
            friendlyName = friendlyName,
            manufacturer = manufacturer,
            modelName = modelName,
            avTransportControlUrl = avTransportUrl,
            renderingControlUrl = renderingControlUrl,
            connectionManagerUrl = connectionManagerUrl
        )
    }

    private fun resolveUrl(base: String, relative: String): String {
        return runCatching {
            if (relative.startsWith("http://", true) || relative.startsWith("https://", true)) {
                relative
            } else {
                URL(URL(base), relative).toString()
            }
        }.getOrDefault(relative)
    }

    private fun extractHeader(response: String, headerName: String): String? {
        val prefix = "$headerName:"
        return response.lineSequence()
            .firstOrNull { it.trimStart().startsWith(prefix, ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun buildMSearch(st: String): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: $SSDP_MULTICAST_HOST:$SSDP_PORT\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 3\r\n")
        append("ST: $st\r\n")
        append("\r\n")
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        multicastLock = wifiManager?.createMulticastLock("SmartCastSsdpLock")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseMulticastLock() {
        multicastLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        multicastLock = null
    }

    private data class ParsedDlnaDevice(
        val udn: String,
        val friendlyName: String,
        val manufacturer: String,
        val modelName: String,
        val avTransportControlUrl: String?,
        val renderingControlUrl: String?,
        val connectionManagerUrl: String?
    )

    private companion object {
        const val TAG = "SsdpDiscovery"
        const val SSDP_MULTICAST_HOST = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val LISTEN_WINDOW_MS = 6_000L
        const val SEARCH_TARGET_MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
        const val SEARCH_TARGET_AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    }
}
