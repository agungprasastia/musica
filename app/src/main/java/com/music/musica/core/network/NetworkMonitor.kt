package com.music.musica.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NetworkType {
    WIFI,
    CELLULAR,
    OFFLINE,
}

class NetworkMonitor(context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _networkType = MutableStateFlow(currentType())
    val networkType: StateFlow<NetworkType> = _networkType.asStateFlow()

    val isOnline: Boolean
        get() = _networkType.value != NetworkType.OFFLINE

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = connectivityManager.getNetworkCapabilities(network)
            _networkType.value = caps?.let(::classify) ?: currentType()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            _networkType.value = classify(capabilities)
        }

        override fun onLost(network: Network) {
            val active = connectivityManager.activeNetwork
            _networkType.value = resolveTypeOnLost(
                lostNetwork = network,
                activeNetwork = active,
                classifyActive = {
                    active?.let { connectivityManager.getNetworkCapabilities(it) }
                        ?.let(::classify)
                        ?: NetworkType.OFFLINE
                },
            )
        }
    }

    init {
        runCatching { connectivityManager.registerDefaultNetworkCallback(callback) }
    }

    private fun currentType(): NetworkType {
        val active = connectivityManager.activeNetwork ?: return NetworkType.OFFLINE
        val caps = connectivityManager.getNetworkCapabilities(active) ?: return NetworkType.OFFLINE
        return classify(caps)
    }

    private fun classify(caps: NetworkCapabilities): NetworkType {
        return classifyCapabilities(
            hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            hasWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        )
    }

    internal companion object {
        fun resolveTypeOnLost(
            lostNetwork: Any,
            activeNetwork: Any?,
            classifyActive: () -> NetworkType,
        ): NetworkType {
            if (activeNetwork == null || activeNetwork == lostNetwork) {
                return NetworkType.OFFLINE
            }
            return classifyActive()
        }

        fun classifyCapabilities(
            hasInternet: Boolean,
            hasWifiOrEthernet: Boolean,
            hasCellular: Boolean,
        ): NetworkType {
            if (!hasInternet) return NetworkType.OFFLINE
            return when {
                hasWifiOrEthernet -> NetworkType.WIFI
                hasCellular -> NetworkType.CELLULAR
                else -> NetworkType.WIFI
            }
        }
    }
}
