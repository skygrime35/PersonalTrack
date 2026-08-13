package com.personaltrack.map

import android.net.NetworkCapabilities
import com.personaltrack.data.settings.DownloadConnection
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Exercises [ConnectivityMonitor.isAllowedFor] directly, the pure decision extracted from the platform
 * network callback plumbing. See the corridor prefetch design plan (§5): the fidelity of Robolectric's shadow
 * of [android.net.ConnectivityManager.registerDefaultNetworkCallback] varies across versions, so the callback
 * wiring itself (private [ConnectivityMonitor.currentCapabilities]) is not covered by a JVM unit test here.
 *
 * [NetworkCapabilities.Builder] is a @SystemApi excluded from the public SDK stub jar this project compiles
 * against, so capabilities are built via Robolectric's [ShadowNetworkCapabilities] instead.
 */
@RunWith(RobolectricTestRunner::class)
class ConnectivityMonitorTest {
    private fun capabilitiesWithTransport(transport: Int): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(transport)
        return capabilities
    }

    @Test
    fun `ANY policy allows any non-null capabilities`() {
        assertEquals(
            true,
            ConnectivityMonitor.isAllowedFor(
                DownloadConnection.ANY,
                capabilitiesWithTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            ),
        )
        assertEquals(
            true,
            ConnectivityMonitor.isAllowedFor(
                DownloadConnection.ANY,
                capabilitiesWithTransport(NetworkCapabilities.TRANSPORT_WIFI),
            ),
        )
    }

    @Test
    fun `ANY policy denies when there is no network`() {
        assertEquals(false, ConnectivityMonitor.isAllowedFor(DownloadConnection.ANY, null))
    }

    @Test
    fun `WIFI_ONLY policy allows only wifi transport`() {
        assertEquals(
            true,
            ConnectivityMonitor.isAllowedFor(
                DownloadConnection.WIFI_ONLY,
                capabilitiesWithTransport(NetworkCapabilities.TRANSPORT_WIFI),
            ),
        )
        assertEquals(
            false,
            ConnectivityMonitor.isAllowedFor(
                DownloadConnection.WIFI_ONLY,
                capabilitiesWithTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            ),
        )
    }

    @Test
    fun `WIFI_ONLY policy denies when there is no network`() {
        assertEquals(false, ConnectivityMonitor.isAllowedFor(DownloadConnection.WIFI_ONLY, null))
    }
}
