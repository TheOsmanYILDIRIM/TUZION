package io.github.theosmanyildirim.tuzion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import io.github.theosmanyildirim.tuzion.ui.Studio

class MainActivity : ComponentActivity() {
    private val resumeRevision = mutableIntStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Studio(resumeRevision.intValue) }
    }
    override fun onResume() {
        super.onResume()
        resumeRevision.intValue++
    }
}
