package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.data.IncomingMessageStore
import com.example.data.WakeWordStore
import com.example.device.SaathiWakeWordService
import com.example.ui.AppContent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or Firebase calls
        configureAppCheck(this, intent)
        handleWakeIntent(intent)

        enableEdgeToEdge()

        setContent {
            AppContent()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    private fun handleWakeIntent(intent: Intent?) {
        val wakeCmd = intent?.getStringExtra(SaathiWakeWordService.EXTRA_WAKE_COMMAND)?.trim()
        if (!wakeCmd.isNullOrEmpty()) {
            WakeWordStore.emitCommand(wakeCmd)
            intent.removeExtra(SaathiWakeWordService.EXTRA_WAKE_COMMAND)
        }
    }

    override fun onStart() {
        super.onStart()
        IncomingMessageStore.setAppInForeground(true)
    }

    override fun onStop() {
        IncomingMessageStore.setAppInForeground(false)
        super.onStop()
    }
}
