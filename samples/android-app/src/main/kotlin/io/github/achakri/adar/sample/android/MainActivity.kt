package io.github.achakri.adar.sample.android

import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import io.github.achakri.adar.compose.ADARNavHost
import io.github.achakri.adar.runtime.ADARPlatformBridge
import io.github.achakri.adar.sample.SampleScreens

private const val STATE_KEY = "adar.state"

/** The development machine, as the emulator sees it. */
private const val STUB_URL = "http://10.0.2.2:8787/inference"

class MainActivity : ComponentActivity() {
    private lateinit var bridge: ADARPlatformBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Opt-in, debug builds only: `adb shell am start -n …/.MainActivity --ez cloudStub true`.
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val backendUrl = STUB_URL.takeIf { debuggable && intent.getBooleanExtra("cloudStub", false) }
        val (runtime, platform) =
            (application as SampleApplication).runtime(savedInstanceState?.getString(STATE_KEY), backendUrl)
        bridge = platform
        setContent {
            MaterialTheme {
                Surface {
                    ADARNavHost(runtime) {
                        screen(SampleScreens.login) { LoginRoute(it) }
                        screen(SampleScreens.home) { HomeRoute(it) }
                        screen(SampleScreens.account) { AccountRoute(it) }
                        screen(SampleScreens.payment) { PaymentRoute(it, platform) }
                        screen(SampleScreens.profile) { ProfileRoute(it) }
                        screen(SampleScreens.assistant) { AssistantRoute(it) }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_KEY, bridge.saveState())
    }
}
