package dev.droiddive.android

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.droiddive.android.ui.DroidDiveApp
import dev.droiddive.android.ui.theme.DroidDiveTheme

/**
 * Single activity for DroidDive.
 *
 * The activity itself is intentionally thin: it enables edge-to-edge drawing (required from
 * Android 15 / targetSdk 35+), applies the dark system-bar style used by the DroidDive theme, and
 * hosts [DroidDiveApp]. All permission/consent launchers live in the Compose tree
 * (see `ui/DroidDiveApp.kt`) so they survive configuration changes via `rememberLauncherForActivityResult`.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            DroidDiveTheme {
                DroidDiveApp()
            }
        }
    }
}
