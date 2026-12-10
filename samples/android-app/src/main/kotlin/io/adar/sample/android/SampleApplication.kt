package io.adar.sample.android

import android.app.Application
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.adar.contracts.ADARSession
import io.adar.contracts.AppLifecycle
import io.adar.runtime.ADARApplicationRuntime
import io.adar.runtime.ADARPlatformBridge
import io.adar.sample.createSampleRuntime

/** The runtime lives as long as the process, so it survives configuration changes on its own. */
class SampleApplication : Application() {
    private var current: Pair<ADARApplicationRuntime, ADARPlatformBridge>? = null

    /** Created by the first activity, which is the one holding any saved state after process death. */
    fun runtime(restoredState: String?): Pair<ADARApplicationRuntime, ADARPlatformBridge> =
        current ?: create(restoredState).also { current = it }

    private fun create(restoredState: String?): Pair<ADARApplicationRuntime, ADARPlatformBridge> {
        // Stands in for the real auth layer persisting its own session.
        val auth = getSharedPreferences("auth", MODE_PRIVATE)
        val runtime = createSampleRuntime(auth.getBoolean("signedIn", false), restoredState)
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
        return runtime to bridge
    }
}
