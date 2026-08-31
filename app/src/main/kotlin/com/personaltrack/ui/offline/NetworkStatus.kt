package com.personaltrack.ui.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** True when [context]'s active network is Wi-Fi right now — see [rememberIsOnWifi] for the observed,
 *  recomposition-friendly version used on screen. */
private fun isOnWifiNow(context: Context): Boolean {
    val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
    val network = connectivityManager.activeNetwork ?: return false
    val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
}

/**
 * Live "is the active network Wi-Fi" state for the non-blocking "not on Wi-Fi" download note,
 * kept current via [ConnectivityManager.registerNetworkCallback] instead of being re-read from
 * scratch on every unrelated recomposition (the custom-area picker used to call the old
 * `isOnWifi(context)` on every camera-idle event, effectively polling it).
 */
@Composable
fun rememberIsOnWifi(): State<Boolean> {
    val context = LocalContext.current
    val state = remember(context) { mutableStateOf(isOnWifiNow(context)) }

    DisposableEffect(context) {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivityManager == null) {
            onDispose {}
        } else {
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        state.value = isOnWifiNow(context)
                    }

                    override fun onLost(network: Network) {
                        state.value = isOnWifiNow(context)
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        state.value = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    }
                }
            connectivityManager.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
            onDispose { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    return state
}
