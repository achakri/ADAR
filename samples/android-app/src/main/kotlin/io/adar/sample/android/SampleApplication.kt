package io.adar.sample.android

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.adar.contracts.AppLifecycle
import io.adar.runtime.ADARApplicationRuntime
import io.adar.runtime.ADARPlatformBridge
import io.adar.sample.createSampleRuntime

/** The runtime lives as long as the process, so it survives configuration changes on its own. */
class SampleApplication : Application() {
    lateinit var runtime: ADARApplicationRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        runtime = createSampleRuntime()
        runtime.start()
        val bridge = ADARPlatformBridge(runtime)
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = bridge.appLifecycle(AppLifecycle.FOREGROUND)
                override fun onStop(owner: LifecycleOwner) = bridge.appLifecycle(AppLifecycle.BACKGROUND)
            },
        )
    }
}
