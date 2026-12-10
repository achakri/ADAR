package io.adar.sample.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import io.adar.compose.ADARNavHost
import io.adar.runtime.ADARPlatformBridge
import io.adar.sample.SampleScreens

private const val STATE_KEY = "adar.state"

class MainActivity : ComponentActivity() {
    private lateinit var bridge: ADARPlatformBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val (runtime, platform) = (application as SampleApplication).runtime(savedInstanceState?.getString(STATE_KEY))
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
