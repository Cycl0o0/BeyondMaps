package org.beyondmaps.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** Whether the phone has a network. */
class Network(context: Context, scope: CoroutineScope) {
    private val system = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(system.activeNetwork != null)

    /** As Android says, at once: what waits for a network goes on. */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    /** There has been none for a while: a bridge, or the change from one network to another, is not worth telling. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val gone: StateFlow<Boolean> = _online.transformLatest { on ->
        delay(if (on) BACK_MS else GONE_MS)
        emit(!on)
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)

    /** Its data is paid for by how much there is. */
    val metered: Boolean get() = system.isActiveNetworkMetered

    init {
        system.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var blocked = false
            private var internet = false

            private fun tell() {
                _online.value = internet && !blocked
            }

            override fun onCapabilitiesChanged(network: android.net.Network, capabilities: NetworkCapabilities) {
                internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                tell()
            }

            /** A firewall, or the data saver, keeps this app from it. */
            override fun onBlockedStatusChanged(network: android.net.Network, now: Boolean) {
                blocked = now
                tell()
            }

            override fun onLost(network: android.net.Network) {
                internet = false
                tell()
            }
        })
    }

    private companion object {
        const val GONE_MS = 4_000L
        const val BACK_MS = 1_500L
    }
}
