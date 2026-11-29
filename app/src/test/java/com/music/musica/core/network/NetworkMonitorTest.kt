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
}
