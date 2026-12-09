// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Emits a signal whenever the device's active network route changes. */
interface NetworkChangeMonitor {
    val networkChanges: Flow<Unit>
}

/**
 * Android [NetworkChangeMonitor] backed by [ConnectivityManager.registerDefaultNetworkCallback].
 */
class AndroidNetworkChangeMonitor(
    context: Context,
) : NetworkChangeMonitor {
    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission")
    override val networkChanges: Flow<Unit> = callbackFlow {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        if (connectivity == null) {
            awaitClose { }
            return@callbackFlow
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            private var lastSignature: String? = null

            override fun onAvailable(network: Network) {
                emitIfChanged(network.toString())
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val wifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val eth = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                val cell = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                emitIfChanged("$network|$wifi|$eth|$cell")
            }

            override fun onLost(network: Network) {
                emitIfChanged("lost|$network")
            }

            private fun emitIfChanged(signature: String) {
                if (signature == lastSignature) return
                lastSignature = signature
                trySend(Unit)
            }
        }

        val registered = runCatching {
            connectivity.registerDefaultNetworkCallback(callback)
        }.isSuccess

        awaitClose {
            if (registered) {
                runCatching { connectivity.unregisterNetworkCallback(callback) }
            }
        }
    }.conflate()
}
