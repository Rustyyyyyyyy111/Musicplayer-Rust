package com.laughing.musicplayer.integrations

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.laughing.musicplayer.audio.PlaybackFailureCategory
import com.laughing.musicplayer.core.util.ActivityLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

enum class NetworkTransport {
    NONE,
    WIFI,
    CELLULAR,
    OTHER
}

data class NetworkStatus(
    val isConnected: Boolean = true,
    val transport: NetworkTransport = NetworkTransport.WIFI,
    val generation: Long = 0L
)

interface NetworkConnectivityMonitor {
    val status: StateFlow<NetworkStatus>
    fun isConnected(): Boolean
    fun refreshCurrentStatus(): NetworkStatus
    fun release()
}

class AndroidNetworkMonitor(
    context: Context,
    private val logger: ActivityLogger
) : NetworkConnectivityMonitor {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val generationCounter = AtomicLong(0L)
    private val _status = MutableStateFlow(readCurrentStatus(generationCounter.get()))
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private var registered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            updateFromSystem("available")
        }

        override fun onLost(network: Network) {
            updateFromSystem("lost")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            updateFromSystem("capabilities_changed", networkCapabilities)
        }
    }

    init {
        if (!isRobolectricEnvironment() && connectivityManager != null) {
            runCatching {
                connectivityManager?.registerDefaultNetworkCallback(networkCallback)
                registered = true
            }
        }
    }

    override fun isConnected(): Boolean = _status.value.isConnected

    override fun refreshCurrentStatus(): NetworkStatus {
        val prev = _status.value
        val next = readCurrentStatus(prev.generation)
        if (next.isConnected != prev.isConnected || next.transport != prev.transport) {
            val bumped = next.copy(generation = generationCounter.incrementAndGet())
            _status.value = bumped
            return bumped
        }
        return prev
    }

    private fun updateFromSystem(event: String, explicitCaps: NetworkCapabilities? = null) {
        val prev = _status.value
        val current = readCurrentStatus(prev.generation, explicitCaps)
        if (current.isConnected != prev.isConnected || current.transport != prev.transport) {
            val bumped = current.copy(generation = generationCounter.incrementAndGet())
            _status.value = bumped
            logger.log(
                PlaybackFailureCategory.NETWORK_HTTP.logCategory,
                if (bumped.isConnected) "INFO" else "WARN",
                "Network changed ($event): connected=${bumped.isConnected}, transport=${bumped.transport.name}, gen=${bumped.generation}"
            )
        }
    }

    private fun readCurrentStatus(
        currentGeneration: Long,
        explicitCaps: NetworkCapabilities? = null
    ): NetworkStatus {
        val cm = connectivityManager ?: return NetworkStatus(true, NetworkTransport.OTHER, currentGeneration)
        return runCatching {
            val activeNetwork = cm.activeNetwork
            val caps = explicitCaps ?: activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (caps == null) {
                @Suppress("DEPRECATION")
                val activeInfo = cm.activeNetworkInfo
                @Suppress("DEPRECATION")
                val legacyConnected = activeInfo?.isConnected == true
                @Suppress("DEPRECATION")
                val legacyTransport = when {
                    !legacyConnected -> NetworkTransport.NONE
                    activeInfo?.type == ConnectivityManager.TYPE_WIFI -> NetworkTransport.WIFI
                    activeInfo?.type == ConnectivityManager.TYPE_MOBILE -> NetworkTransport.CELLULAR
                    else -> NetworkTransport.OTHER
                }
                return@runCatching NetworkStatus(legacyConnected, legacyTransport, currentGeneration)
            }

            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isValidatedOrLegacy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                // On some OEMs or captive portals during transition, VALIDATED can lag briefly;
                // require INTERNET capability so we don't block valid sockets prematurely.
                hasInternet
            } else {
                hasInternet
            }
            val transport = when {
                !isValidatedOrLegacy -> NetworkTransport.NONE
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
                else -> NetworkTransport.OTHER
            }
            NetworkStatus(isValidatedOrLegacy, transport, currentGeneration)
        }.getOrDefault(NetworkStatus(true, NetworkTransport.OTHER, currentGeneration))
    }

    private fun isRobolectricEnvironment(): Boolean {
        return Build.FINGERPRINT.equals("robolectric", ignoreCase = true) ||
            Build.HARDWARE.equals("robolectric", ignoreCase = true)
    }

    override fun release() {
        if (registered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            registered = false
        }
    }
}
