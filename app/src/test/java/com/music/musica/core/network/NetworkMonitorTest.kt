package com.music.musica.core.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkMonitorTest {

    @Test
    fun classifyCapabilities_returnsOfflineWhenMissingInternetCapability() {
        assertEquals(
            NetworkType.OFFLINE,
            NetworkMonitor.classifyCapabilities(
                hasInternet = false,
                hasWifiOrEthernet = true,
                hasCellular = false,
            ),
        )
        assertEquals(
            NetworkType.OFFLINE,
            NetworkMonitor.classifyCapabilities(
                hasInternet = false,
                hasWifiOrEthernet = false,
                hasCellular = true,
            ),
        )
    }

    @Test
    fun classifyCapabilities_mapsWifiCellularAndVpnFallbackProperly() {
        assertEquals(
            NetworkType.WIFI,
            NetworkMonitor.classifyCapabilities(
                hasInternet = true,
                hasWifiOrEthernet = true,
                hasCellular = true,
            ),
        )
        assertEquals(
            NetworkType.CELLULAR,
            NetworkMonitor.classifyCapabilities(
                hasInternet = true,
                hasWifiOrEthernet = false,
                hasCellular = true,
            ),
        )
        assertEquals(
            NetworkType.WIFI,
            NetworkMonitor.classifyCapabilities(
                hasInternet = true,
                hasWifiOrEthernet = false,
                hasCellular = false,
            ),
        )
    }

    @Test
    fun resolveTypeOnLost_marksOfflineWhenLostNetworkIsStillReportedActiveOrNull() {
        // Android often invokes onLost(net) while activeNetwork still returns net.
        assertEquals(
            NetworkType.OFFLINE,
            NetworkMonitor.resolveTypeOnLost(
                lostNetwork = "wifi-1",
                activeNetwork = "wifi-1",
                classifyActive = { NetworkType.WIFI },
            ),
        )
        assertEquals(
            NetworkType.OFFLINE,
            NetworkMonitor.resolveTypeOnLost(
                lostNetwork = "wifi-1",
                activeNetwork = null,
                classifyActive = { NetworkType.WIFI },
            ),
        )
    }

    @Test
    fun resolveTypeOnLost_preservesSurvivingNetworkDuringHandoff() {
        assertEquals(
            NetworkType.CELLULAR,
            NetworkMonitor.resolveTypeOnLost(
                lostNetwork = "wifi-1",
                activeNetwork = "cell-2",
                classifyActive = { NetworkType.CELLULAR },
            ),
        )
    }
}
