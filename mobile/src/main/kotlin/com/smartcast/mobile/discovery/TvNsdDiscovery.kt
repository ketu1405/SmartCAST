package com.smartcast.mobile.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.smartcast.protocol.ProtocolConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

enum class TvProtocol {
    CINECAST_PRO,
    GOOGLE_CAST,
    DLNA
}

data class DiscoveredTv(
    val id: String,
    val name: String,
    val model: String,
    val host: String,
    val port: Int,
    val maxWidth: Int,
    val maxHeight: Int,
    val supportsHevc: Boolean,
    val supportsHdr10: Boolean,
    val freeStorageMb: Long,
    val serviceName: String,
    val protocol: TvProtocol = TvProtocol.CINECAST_PRO,
    val manufacturer: String = "",
    val avTransportControlUrl: String? = null,
    val renderingControlUrl: String? = null,
    val connectionManagerUrl: String? = null
)

/**
 * Discovers `_cinecast._tcp.` receivers on the LAN.
 * - Uses `registerServiceInfoCallback` on API 34+ for live updates.
 * - Serializes `resolveService` behind a [Mutex] on API 28–33 to avoid `FAILURE_ALREADY_ACTIVE`.
 */
class TvNsdDiscovery(
    context: Context,
    private val scope: CoroutineScope
) {
    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val resolveMutex = Mutex()
    private val tvMap = LinkedHashMap<String, DiscoveredTv>()
    private val _discoveredTvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val discoveredTvs: StateFlow<List<DiscoveredTv>> = _discoveredTvs.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val serviceCallbacks = HashMap<String, Any>()

    @Synchronized
    fun startDiscovery() {
        if (discoveryListener != null || nsdManager == null) return
        acquireMulticastLock()
        _isSearching.value = true

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.i(TAG, "NSD discovery started for $regType")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains(ProtocolConstants.NSD_SERVICE_TYPE_NO_DOT)) return
                handleServiceFound(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                synchronized(this@TvNsdDiscovery) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val cb = serviceCallbacks.remove(service.serviceName)
                        if (cb is NsdManager.ServiceInfoCallback) {
                            runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
                        }
                    }
                    tvMap.entries.removeAll { it.value.serviceName == service.serviceName }
                    _discoveredTvs.value = tvMap.values.toList()
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isSearching.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Start discovery failed: $errorCode")
                _isSearching.value = false
                stopDiscovery()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isSearching.value = false
            }
        }

        discoveryListener = listener
        runCatching {
            nsdManager?.discoverServices(
                ProtocolConstants.NSD_SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                listener
            )
        }.onFailure { err ->
            Log.e(TAG, "discoverServices threw", err)
            discoveryListener = null
            _isSearching.value = false
            releaseMulticastLock()
        }
    }

    private fun handleServiceFound(service: NsdServiceInfo) {
        val manager = nsdManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            synchronized(this) {
                if (serviceCallbacks.containsKey(service.serviceName)) return
                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                        Log.w(TAG, "ServiceInfoCallback failed: $errorCode")
                    }

                    override fun onServiceUpdated(info: NsdServiceInfo) {
                        upsertResolved(info)
                    }

                    override fun onServiceLost() {
                        synchronized(this@TvNsdDiscovery) {
                            tvMap.entries.removeAll { it.value.serviceName == service.serviceName }
                            _discoveredTvs.value = tvMap.values.toList()
                        }
                    }

                    override fun onServiceInfoCallbackUnregistered() = Unit
                }
                serviceCallbacks[service.serviceName] = cb
                runCatching {
                    manager.registerServiceInfoCallback(service, callbackExecutor, cb)
                }
            }
        } else {
            scope.launch(Dispatchers.IO) {
                resolveMutex.withLock {
                    val resolved = withTimeoutOrNull(5_000L) {
                        resolveLegacy(manager, service)
                    }
                    if (resolved != null) upsertResolved(resolved)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveLegacy(
        manager: NsdManager,
        service: NsdServiceInfo
    ): NsdServiceInfo? = suspendCancellableCoroutine { cont ->
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                if (cont.isActive) cont.resume(serviceInfo)
            }
        }
        runCatching {
            manager.resolveService(service, listener)
        }.onFailure {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun upsertResolved(info: NsdServiceInfo) {
        val ipv4Host = extractPreferredIpv4(info) ?: return
        val port = info.port
        if (port <= 0) return

        val attrs = info.attributes.mapValues { (_, v) ->
            v?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
        }
        val id = attrs["id"].orEmpty().ifBlank { "${ipv4Host}:$port" }
        val name = attrs["name"].orEmpty().ifBlank {
            info.serviceName.removePrefix("CineCast-").ifBlank { "SmartCAST TV" }
        }
        val tv = DiscoveredTv(
            id = id,
            name = name,
            model = attrs["model"].orEmpty(),
            host = ipv4Host,
            port = port,
            maxWidth = attrs["maxW"]?.toIntOrNull() ?: 1920,
            maxHeight = attrs["maxH"]?.toIntOrNull() ?: 1080,
            supportsHevc = attrs["hevc"] == "1",
            supportsHdr10 = attrs["hdr10"] == "1",
            freeStorageMb = attrs["freeMb"]?.toLongOrNull() ?: 0L,
            serviceName = info.serviceName
        )

        synchronized(this) {
            tvMap[id] = tv
            _discoveredTvs.value = tvMap.values.toList()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractPreferredIpv4(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val v4 = info.hostAddresses
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            if (v4 != null) return v4.hostAddress
        }
        val legacyHost = info.host
        if (legacyHost is Inet4Address && !legacyHost.isLoopbackAddress && legacyHost.isSiteLocalAddress) {
            return legacyHost.hostAddress
        }
        return legacyHost?.hostAddress?.takeIf { !it.startsWith("fe80") && it != "127.0.0.1" }
    }

    @Synchronized
    fun stopDiscovery() {
        val listener = discoveryListener
        discoveryListener = null
        if (listener != null && nsdManager != null) {
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && nsdManager != null) {
            serviceCallbacks.values.forEach { cb ->
                if (cb is NsdManager.ServiceInfoCallback) {
                    runCatching { nsdManager?.unregisterServiceInfoCallback(cb) }
                }
            }
            serviceCallbacks.clear()
        }
        _isSearching.value = false
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        multicastLock = wifiManager?.createMulticastLock("SmartCastMobileMulticastLock")?.apply {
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

    private companion object {
        const val TAG = "TvNsdDiscovery"
    }
}
