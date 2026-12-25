package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.data.IncomingMessageStore
import com.example.ui.AppContent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or Firebase calls
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            AppContent()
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
