package io.github.theosmanyildirim.tuzion

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import io.github.theosmanyildirim.tuzion.ui.Studio

class MainActivity : ComponentActivity() {
    private val resumeRevision = mutableIntStateOf(0)
    private var darkBars = false

    private fun applyBarStyle() {
        // Explicit theme styles, rather than relying on automatic system-night detection.
        val style = if (darkBars) SystemBarStyle.dark(Color.TRANSPARENT)
        else SystemBarStyle.light(Color.TRANSPARENT, Color.BLACK)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val theme = getSharedPreferences("tuzion_library_v1", MODE_PRIVATE).getString("theme", "system")
        darkBars = theme == "dark" || (theme != "light" &&
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        applyBarStyle()
        setContent {
            Studio(resumeRevision.intValue) { dark ->
                if (darkBars != dark) {
                    darkBars = dark
                    applyBarStyle()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyBarStyle()
    }

    override fun onResume() {
        super.onResume()
        resumeRevision.intValue++
    }
}
