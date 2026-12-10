package io.adar.sample.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import io.adar.compose.ADARNavHost
import io.adar.sample.SampleScreens

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val runtime = (application as SampleApplication).runtime
        setContent {
            MaterialTheme {
                Surface {
                    ADARNavHost(runtime) {
                        screen(SampleScreens.home) { HomeRoute(it) }
                        screen(SampleScreens.account) { AccountRoute(it) }
                    }
                }
            }
        }
    }
}
