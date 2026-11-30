package club.laindon.mesh.hub

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import club.laindon.mesh.service.MeshState
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The hub's Wi-Fi access point, so people with an iPhone, or no app, can reach the noticeboard
 * in a browser.
 *
 * Android's local-only hotspot carries no internet and invents a random SSID and password every
 * time, which is why the hub screen shows them as a QR code: nobody is typing a 16-character
 * random password on a cold evening. The alternative, a normal tethering hotspot with a fixed
 * name, cannot be set programmatically and has to be configured by hand on the hub phone.
 *
 * Needs NEARBY_WIFI_DEVICES granted (ACCESS_FINE_LOCATION before Android 13), and Android 8.0
 * or newer. On older phones the hub still works for app users, just without the web page.
 */
@RequiresApi(Build.VERSION_CODES.O)
class LocalHotspot(context: Context) {

    private val app = context.applicationContext
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    @SuppressLint("MissingPermission")
    fun start(onError: (String) -> Unit) {
        if (reservation != null) return

        val wifi = app.getSystemService(WifiManager::class.java)
        if (wifi == null) {
            onError("No Wi-Fi service on this device")
            return
        }
        try {
            wifi.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                        reservation = res
                        publish(res)
                    }

                    override fun onStopped() {
                        reservation = null
                        MeshState.setHotspot(null)
                        MeshState.event("Hotspot stopped")
                    }

                    override fun onFailed(reason: Int) {
                        reservation = null
                        MeshState.setHotspot(null)
                        val on = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) "Wi-Fi and location are" else "Wi-Fi is"
                        onError("Hotspot failed (reason " + reason + ") - check $on on")
                    }
                },
                null,
            )
        } catch (e: Exception) {
            Log.w(TAG, "startLocalOnlyHotspot threw", e)
            onError("Hotspot could not start: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    fun stop() {
        reservation?.close()
        reservation = null
        MeshState.setHotspot(null)
    }

    @SuppressLint("MissingPermission")
    private fun publish(res: WifiManager.LocalOnlyHotspotReservation) {
        val (ssid, password) = credentials(res)
        val url = "http://" + hotspotAddress() + ":" + HubWebServer.PORT + "/"
        MeshState.setHotspot(MeshState.Hotspot(ssid, password, url))
        MeshState.event("Hotspot up: " + ssid)
    }

    private fun credentials(res: WifiManager.LocalOnlyHotspotReservation): Pair<String, String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = res.softApConfiguration
            (config.ssid ?: "unknown") to (config.passphrase ?: "")
        } else {
            @Suppress("DEPRECATION")
            val config = res.wifiConfiguration
            (config?.SSID ?: "unknown") to (config?.preSharedKey ?: "")
        }

    /**
     * The address clients will reach us on. The hotspot interface is usually ap0 or swlan0 and
     * sits on 192.168.43.x or 192.168.49.x; fall back to any site-local IPv4 we can find.
     */
    private fun hotspotAddress(): String {
        val candidates = mutableListOf<Pair<String, String>>()
        runCatching {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        candidates.add(iface.name to addr.hostAddress.orEmpty())
                    }
                }
            }
        }
        val preferred = candidates.firstOrNull { (name, _) ->
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("wlan1")
        }
        return (preferred ?: candidates.firstOrNull())?.second ?: "192.168.43.1"
    }

    private companion object {
        const val TAG = "LocalHotspot"
    }
}
