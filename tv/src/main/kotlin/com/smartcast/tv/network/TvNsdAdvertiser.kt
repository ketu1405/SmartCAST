package com.smartcast.tv.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.ProtocolConstants

/**
 * Registers `_cinecast._tcp.` on Android NSD (mDNS) and manages `WifiManager.MulticastLock`
 * strictly while advertising is active.
 */
class TvNsdAdvertiser(private val context: Context) {

    private val nsdManager: NsdManager? =
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var activeListener: NsdManager.RegistrationListener? = null
    private var isRegistered = false

    @Synchronized
    fun startAdvertising(
        port: Int,
        tvName: String,
        capabilities: CastMessage.DeviceCapabilities
    ) {
        if (port <= 0 || nsdManager == null) return
        stopAdvertising()
        acquireMulticastLock()

        val safeName = tvName.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "SmartCAST" }
        val shortId = capabilities.deviceId.take(4).ifEmpty { "tv" }
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "CineCast-$safeName-$shortId"
            serviceType = ProtocolConstants.NSD_SERVICE_TYPE
            this.port = port
            setAttribute("v", ProtocolConstants.PROTOCOL_VERSION.toString())
            setAttribute("id", capabilities.deviceId)
            setAttribute("name", safeName.take(40))
            setAttribute("model", capabilities.model.take(24))
            setAttribute("maxW", capabilities.maxVideoWidth.toString())
            setAttribute("maxH", capabilities.maxVideoHeight.toString())
            setAttribute("hevc", if (capabilities.supportedCodecs.contains("video/hevc")) "1" else "0")
            setAttribute("hdr10", if (capabilities.hdrSupported) "1" else "0")
            setAttribute("freeMb", capabilities.freeStorageMb.toString())
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                isRegistered = true
                Log.i(TAG, "Registered NSD service: ${info.serviceName} on port $port")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                isRegistered = false
                Log.w(TAG, "NSD registration failed (code=$errorCode)")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                isRegistered = false
                Log.i(TAG, "Unregistered NSD service: ${info.serviceName}")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                isRegistered = false
                Log.w(TAG, "NSD unregistration failed (code=$errorCode)")
            }
        }

        activeListener = listener
        runCatching {
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { err ->
            Log.e(TAG, "Failed to register NSD service", err)
            releaseMulticastLock()
            activeListener = null
        }
    }

    @Synchronized
    fun updateAdvertisement(
        port: Int,
        tvName: String,
        capabilities: CastMessage.DeviceCapabilities
    ) {
        startAdvertising(port, tvName, capabilities)
    }

    @Synchronized
    fun stopAdvertising() {
        val listener = activeListener
        activeListener = null
        if (listener != null && nsdManager != null) {
            runCatching {
                nsdManager?.unregisterService(listener)
            }.onFailure { err ->
                Log.w(TAG, "Error unregistering NSD listener: ${err.message}")
            }
        }
        isRegistered = false
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        multicastLock = wifiManager?.createMulticastLock("SmartCastTvMulticastLock")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseMulticastLock() {
        multicastLock?.let { lock ->
            if (lock.isHeld) {
                runCatching { lock.release() }
            }
        }
        multicastLock = null
    }

    private companion object {
        const val TAG = "TvNsdAdvertiser"
    }
}
