package io.github.achakri.adar.sample.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.achakri.adar.contracts.ADARSession
import io.github.achakri.adar.contracts.AppLifecycle
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.runtime.ADARApplicationRuntime
import io.github.achakri.adar.runtime.ADARPlatformBridge
import io.github.achakri.adar.sample.createSampleRuntime

/** The runtime lives as long as the process, so it survives configuration changes on its own. */
class SampleApplication : Application() {
    private val runtimes = mutableMapOf<String?, Pair<ADARApplicationRuntime, ADARPlatformBridge>>()

    /** Created by the first activity, which is the one holding any saved state after process death. */
    fun runtime(restoredState: String?, backendUrl: String?): Pair<ADARApplicationRuntime, ADARPlatformBridge> =
        runtimes.getOrPut(backendUrl) { create(restoredState, backendUrl) }

    private fun create(restoredState: String?, backendUrl: String?): Pair<ADARApplicationRuntime, ADARPlatformBridge> {
        // Stands in for the real auth layer persisting its own session.
        val auth = getSharedPreferences("auth", MODE_PRIVATE)
        val runtime = createSampleRuntime(auth.getBoolean("signedIn", false), restoredState, backendUrl = backendUrl)
        runtime.start()
        val bridge = ADARPlatformBridge(runtime)
        bridge.watchApplication { state ->
            auth.edit { putBoolean("signedIn", state.session is ADARSession.Authenticated) }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = bridge.appLifecycle(AppLifecycle.FOREGROUND)
                override fun onStop(owner: LifecycleOwner) = bridge.appLifecycle(AppLifecycle.BACKGROUND)
            },
        )
        reportConnectivity(bridge)
        return runtime to bridge
    }

    /** The runtime routes on this; until it is told, it never uses the cloud. */
    private fun reportConnectivity(bridge: ADARPlatformBridge) {
        val manager = getSystemService(ConnectivityManager::class.java)
        if (manager.activeNetwork == null) bridge.connectivity(Connectivity.OFFLINE)
        manager.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    bridge.connectivity(if (validated) Connectivity.ONLINE else Connectivity.OFFLINE)
                }

                override fun onLost(network: Network) = bridge.connectivity(Connectivity.OFFLINE)
            },
        )
    }
}
