package com.pocketagent.app.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Validated-network state from ConnectivityManager.NetworkCallback (v1.2: runs wait for the network instead of failing). */
object Connectivity {
    val online = MutableStateFlow(true)
    @Volatile private var registered = false

    fun init(c: Context) {
        if (registered) return
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            online.value = check(cm)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { online.value = check(cm) }
                override fun onLost(network: Network) { online.value = check(cm) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    online.value = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                }
            })
            registered = true
        } catch (e: Throwable) { AppErrors.log("Connectivity.init", e) }
    }

    private fun check(cm: ConnectivityManager): Boolean = try {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Throwable) { true }

    /** Waits for a validated network; re-checks every 30 s anyway (some VPNs never report VALIDATED). */
    suspend fun awaitOnline() { withTimeoutOrNull(30_000) { online.first { it } } }
}
