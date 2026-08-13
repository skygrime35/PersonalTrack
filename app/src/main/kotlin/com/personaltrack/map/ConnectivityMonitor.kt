package com.personaltrack.map

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.personaltrack.data.settings.DownloadConnection
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Whether the corridor prefetch drain loop is currently allowed to run, given the user's [DownloadConnection] policy. */
interface ConnectivityMonitorApi {
    fun isAllowed(policy: Flow<DownloadConnection>): Flow<Boolean>
}

/**
 * Tracks the device's default network via [ConnectivityManager.registerDefaultNetworkCallback] and combines it
 * with the stored [DownloadConnection] policy to decide whether corridor prefetch downloads may run.
 *
 * The pure decision — [isAllowedFor] — is factored out and unit-tested directly, rather than relying on
 * Robolectric's shadow of [ConnectivityManager.registerDefaultNetworkCallback], whose fidelity varies across
 * versions (see the corridor prefetch design plan, §5).
 */
class ConnectivityMonitor(private val context: Context) : ConnectivityMonitorApi {
    companion object {
        /** Pure policy decision, kept separate from the platform callback plumbing so it can be tested directly. */
        fun isAllowedFor(
            policy: DownloadConnection,
            capabilities: NetworkCapabilities?,
        ): Boolean =
            when (policy) {
                DownloadConnection.ANY -> capabilities != null
                DownloadConnection.WIFI_ONLY -> capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
    }

    /** Emits the current default network's capabilities, or null when there is none. Fail-safe: emits null if the
     * connectivity service is unavailable, rather than throwing (precedent: [com.personaltrack.ui.offline.isOnWifi]). */
    private val currentCapabilities: Flow<NetworkCapabilities?> =
        callbackFlow {
            val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (connectivityManager == null) {
                trySend(null)
                awaitClose { }
                return@callbackFlow
            }

            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        trySend(connectivityManager.getNetworkCapabilities(network))
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        trySend(networkCapabilities)
                    }

                    override fun onLost(network: Network) {
                        trySend(null)
                    }
                }

            trySend(connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork))
            runCatching { connectivityManager.registerDefaultNetworkCallback(callback) }
                .onFailure { trySend(null) }

            awaitClose { runCatching { connectivityManager.unregisterNetworkCallback(callback) } }
        }

    override fun isAllowed(policy: Flow<DownloadConnection>): Flow<Boolean> =
        combine(policy, currentCapabilities) { downloadConnection, capabilities ->
            isAllowedFor(downloadConnection, capabilities)
        }.distinctUntilChanged()
}
