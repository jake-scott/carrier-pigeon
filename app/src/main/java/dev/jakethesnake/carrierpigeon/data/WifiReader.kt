// SPDX-License-Identifier: Apache-2.0
package dev.jakethesnake.carrierpigeon.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** What the Wi-Fi tile shows. Plain data, so the screen can be previewed without a phone. */
data class WifiStatus(
    /** Wi-Fi radio switched on. */
    val enabled: Boolean,
    val airplaneMode: Boolean,
    val connected: Boolean,
    /** Network name; null when not connected or when Android hides it (no location access). */
    val ssid: String? = null,
    /** Null when unknown (Android 11 doesn't report it). */
    val security: WifiSecurity? = null,
    val generation: WifiGeneration? = null,
    val band: WifiBand? = null,
    /** Current receive (download) link speed in Mbps. */
    val rxMbps: Int? = null,
    /** Current transmit (upload) link speed in Mbps. */
    val txMbps: Int? = null,
    /** Fastest the link could go with this access point. */
    val maxMbps: Int? = null,
    /** Signal strength in dBm. */
    val rssi: Int? = null,
    /** Signal as status-bar bars; null when unknown. */
    val signal: Signal? = null,
    /**
     * A carrier merged network ("W+"): the carrier is carrying the SIM's mobile data over this
     * Wi-Fi, so apps see the internet as coming from the SIM, not from Wi-Fi.
     */
    val carrierMerged: Boolean = false,
) {
    /** Wi-Fi is off only because airplane mode switched it off. */
    val offForAirplane: Boolean get() = airplaneMode && !enabled
}

/** Wi-Fi Alliance generation. [label] is a technical name, the same in every language. */
enum class WifiGeneration(val label: String) {
    WIFI_7("Wi-Fi 7"),
    WIFI_6E("Wi-Fi 6E"),
    WIFI_6("Wi-Fi 6"),
    WIFI_5("Wi-Fi 5"),
    WIFI_4("Wi-Fi 4"),
    WIGIG("WiGig"),
    WIFI_3("Wi-Fi 3"),
    WIFI_2("Wi-Fi 2"),
    WIFI_1("Wi-Fi 1"),
}

/** The connection's security. Worded by ui/Labels.kt, since "Open" and "Enterprise" are translated. */
enum class WifiSecurity {
    OPEN,
    ENHANCED_OPEN,
    WEP,
    WPA2,
    WPA3,
    WPA2_ENTERPRISE,
    WPA3_ENTERPRISE,
    WPA3_ENTERPRISE_192,
    PASSPOINT,
    WAPI,
    OSEN,
    DPP,
}

/** Radio band. The UI formats [ghz] for the locale, e.g. "2,4 GHz" in French. */
enum class WifiBand(val ghz: Double) {
    GHZ_2_4(2.4),
    GHZ_5(5.0),
    GHZ_6(6.0),
    GHZ_60(60.0),
}

/**
 * Reads the Wi-Fi connection: name, security, generation and link speeds. The name (SSID) is
 * location-sensitive, so Android only reveals it with location access and Location switched on.
 */
class WifiReader(context: Context) {
    private val app = context.applicationContext
    private val wifiManager = app.getSystemService(WifiManager::class.java)

    fun hasLocationPermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The system-wide Location switch. Even with permission, the SSID is hidden while it is off. */
    fun locationEnabled(): Boolean = app.getSystemService(LocationManager::class.java)?.isLocationEnabled ?: false

    private fun airplaneMode(): Boolean =
        Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

    /** A snapshot from the older WifiManager API, used before the first callback arrives. */
    @Suppress("DEPRECATION") // connectionInfo is deprecated but still works, and is all Android 11 has.
    fun current(): WifiStatus {
        val info = wifiManager?.connectionInfo?.takeIf { it.networkId != -1 }
        return snapshot(info)
    }

    /**
     * Live Wi-Fi status. Collect it again after location access is granted: the network callback
     * only gets the SSID if the permission was held when it was registered.
     */
    fun updates(): Flow<WifiStatus> = callbackFlow {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        var wifiNetwork: Network? = null
        var lastInfo: WifiInfo? = null
        // Carrier merged Wi-Fi (W+), which the request above can't see: shown when there is no ordinary Wi-Fi.
        var carrierNetwork: Network? = null
        var carrierInfo: WifiInfo? = null
        // RSSI from the latest RSSI_CHANGED broadcast. Android only sends new capabilities when the
        // signal crosses a bar, so this keeps the dBm current in between.
        var latestRssi: Int? = null
        fun push() {
            val onCarrierWifi = wifiNetwork == null && carrierNetwork != null
            val info = if (onCarrierWifi) carrierInfo else if (wifiNetwork != null) lastInfo ?: legacyInfo() else null
            trySend(snapshot(info, latestRssi, onCarrierWifi))
        }

        val handleCaps: (Network, NetworkCapabilities) -> Unit = { network, caps ->
            wifiNetwork = network
            lastInfo = caps.transportInfo as? WifiInfo
            latestRssi = null
            push()
        }
        val handleLost: (Network) -> Unit = { network ->
            if (network == wifiNetwork) {
                wifiNetwork = null
                lastInfo = null
                latestRssi = null
            }
            push()
        }
        val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = handleCaps(network, caps)
                override fun onLost(network: Network) = handleLost(network)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = handleCaps(network, caps)
                override fun onLost(network: Network) = handleLost(network)
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(request, callback)

        // Carrier merged Wi-Fi is managed by the carrier's virtual network (VCN) and isn't offered for
        // general use, so the default request skips it. Listen to every Wi-Fi network and keep only those.
        val carrierCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    when {
                        isCarrierManaged(caps) -> { carrierNetwork = network; carrierInfo = caps.transportInfo as? WifiInfo }
                        network == carrierNetwork -> { carrierNetwork = null; carrierInfo = null }
                        else -> return
                    }
                    push()
                }

                override fun onLost(network: Network) {
                    if (network != carrierNetwork) return
                    carrierNetwork = null
                    carrierInfo = null
                    push()
                }
            }
        } else {
            null
        }
        if (carrierCallback != null) {
            try {
                val everyWifi = NetworkRequest.Builder()
                    .clearCapabilities()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                cm.registerNetworkCallback(everyWifi, carrierCallback)
            } catch (e: RuntimeException) {
                // Not allowed on this phone: carrier Wi-Fi just isn't shown on the Wi-Fi tile.
                Log.w(TAG, "carrier Wi-Fi callback failed", e)
            }
        }

        // Wi-Fi switched on or off, or airplane mode toggled, with no network change to tell us.
        // Also the signal strength, which changes far more often than the capabilities.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == WifiManager.RSSI_CHANGED_ACTION) {
                    latestRssi = intent.getIntExtra(WifiManager.EXTRA_NEW_RSSI, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
                }
                push()
            }
        }
        val filter = IntentFilter().apply {
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.RSSI_CHANGED_ACTION)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        trySend(current())
        awaitClose {
            cm.unregisterNetworkCallback(callback)
            if (carrierCallback != null) {
                try {
                    cm.unregisterNetworkCallback(carrierCallback)
                } catch (e: IllegalArgumentException) {
                    // It never registered.
                }
            }
            app.unregisterReceiver(receiver)
        }
    }.distinctUntilChanged()

    @Suppress("DEPRECATION")
    private fun legacyInfo(): WifiInfo? = wifiManager?.connectionInfo?.takeIf { it.networkId != -1 }

    /**
     * [rssiOverride], when set, is a newer signal reading than the one in [info]. [carrierMerged]:
     * [info] is the carrier's Wi-Fi (W+), which can be connected while [info] is still unknown.
     */
    private fun snapshot(info: WifiInfo?, rssiOverride: Int? = null, carrierMerged: Boolean = false): WifiStatus {
        val enabled = wifiManager?.isWifiEnabled ?: false
        val airplane = airplaneMode()
        if (carrierMerged && info == null) {
            return WifiStatus(enabled = enabled, airplaneMode = airplane, connected = true, carrierMerged = true)
        }
        if (info == null || !enabled) return WifiStatus(enabled = enabled, airplaneMode = airplane, connected = false)
        val rssi = (rssiOverride ?: info.rssi).takeIf { it > -127 && it < 0 }
        return WifiStatus(
            enabled = true,
            airplaneMode = airplane,
            connected = true,
            ssid = ssidOf(info),
            security = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) securityName(info.currentSecurityType) else null,
            generation = generationName(
                info.wifiStandard,
                info.frequency,
                maxOf(info.maxSupportedRxLinkSpeedMbps, info.maxSupportedTxLinkSpeedMbps, info.linkSpeed),
            ),
            band = bandName(info.frequency),
            rxMbps = info.rxLinkSpeedMbps.takeIf { it > 0 },
            txMbps = info.txLinkSpeedMbps.takeIf { it > 0 },
            maxMbps = maxOf(info.maxSupportedRxLinkSpeedMbps, info.maxSupportedTxLinkSpeedMbps).takeIf { it > 0 },
            rssi = rssi,
            signal = rssi?.let { signalOf(it) },
            carrierMerged = carrierMerged,
        )
    }

    /** Bars the way the status bar draws them: Android's own level for [rssi], scaled to four bars. */
    private fun signalOf(rssi: Int): Signal? {
        val wm = wifiManager ?: return null
        return Signal.fromLevel(wm.calculateSignalLevel(rssi), wm.maxSignalLevel, rssi)
    }

    companion object {
        private const val TAG = "WifiReader"

        /**
         * Carrier merged Wi-Fi ("W+"): a Wi-Fi network managed by the carrier's virtual network (VCN),
         * which carries the SIM's data over it. WifiInfo.isCarrierMerged() would say so directly, but
         * it is a system API; every ordinary Wi-Fi network has NOT_VCN_MANAGED, and only these lack it.
         * Android 11 has no VCN.
         */
        @SuppressLint("WrongConstant") // NET_CAPABILITY_NOT_VCN_MANAGED is a real capability, see below.
        fun isCarrierManaged(caps: NetworkCapabilities): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasCapability(NET_CAPABILITY_NOT_VCN_MANAGED)

        /**
         * NetworkCapabilities.NET_CAPABILITY_NOT_VCN_MANAGED (Android 12). The constant is a system
         * API, so apps can't name it, but hasCapability() is public and system API values never change.
         */
        private const val NET_CAPABILITY_NOT_VCN_MANAGED = 28

        /** Android wraps a readable SSID in quotes and uses "<unknown ssid>" when it hides it. */
        fun ssidOf(info: WifiInfo): String? {
            val raw = info.ssid ?: return null
            if (raw == WifiManager.UNKNOWN_SSID || raw.isBlank()) return null
            return raw.removeSurrounding("\"").takeIf { it.isNotBlank() }
        }

        fun securityName(type: Int): WifiSecurity? = when (type) {
            WifiInfo.SECURITY_TYPE_OPEN -> WifiSecurity.OPEN
            WifiInfo.SECURITY_TYPE_OWE -> WifiSecurity.ENHANCED_OPEN
            WifiInfo.SECURITY_TYPE_WEP -> WifiSecurity.WEP
            WifiInfo.SECURITY_TYPE_PSK -> WifiSecurity.WPA2
            WifiInfo.SECURITY_TYPE_SAE -> WifiSecurity.WPA3
            WifiInfo.SECURITY_TYPE_EAP -> WifiSecurity.WPA2_ENTERPRISE
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> WifiSecurity.WPA3_ENTERPRISE
            WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> WifiSecurity.WPA3_ENTERPRISE_192
            WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2, WifiInfo.SECURITY_TYPE_PASSPOINT_R3 -> WifiSecurity.PASSPOINT
            WifiInfo.SECURITY_TYPE_WAPI_PSK, WifiInfo.SECURITY_TYPE_WAPI_CERT -> WifiSecurity.WAPI
            WifiInfo.SECURITY_TYPE_OSEN -> WifiSecurity.OSEN
            WifiInfo.SECURITY_TYPE_DPP -> WifiSecurity.DPP
            else -> null
        }

        /**
         * Wi-Fi Alliance generation. Android lumps 802.11a/b/g together as "legacy", so tell them
         * apart by band and speed: 11a is the only one on 5 GHz, and 11b tops out at 11 Mbps.
         */
        fun generationName(standard: Int, frequencyMhz: Int, maxMbps: Int): WifiGeneration? = when (standard) {
            ScanResult.WIFI_STANDARD_11BE -> WifiGeneration.WIFI_7
            ScanResult.WIFI_STANDARD_11AX -> if (frequencyMhz >= 5925) WifiGeneration.WIFI_6E else WifiGeneration.WIFI_6
            ScanResult.WIFI_STANDARD_11AC -> WifiGeneration.WIFI_5
            ScanResult.WIFI_STANDARD_11N -> WifiGeneration.WIFI_4
            ScanResult.WIFI_STANDARD_11AD -> WifiGeneration.WIGIG
            ScanResult.WIFI_STANDARD_LEGACY -> when {
                frequencyMhz >= 4900 -> WifiGeneration.WIFI_2
                maxMbps in 1..11 -> WifiGeneration.WIFI_1
                else -> WifiGeneration.WIFI_3
            }
            else -> null
        }

        fun bandName(frequencyMhz: Int): WifiBand? = when (frequencyMhz) {
            in 2400..2500 -> WifiBand.GHZ_2_4
            in 4900..5899 -> WifiBand.GHZ_5
            in 5925..7125 -> WifiBand.GHZ_6
            in 57000..71000 -> WifiBand.GHZ_60
            else -> null
        }
    }
}
