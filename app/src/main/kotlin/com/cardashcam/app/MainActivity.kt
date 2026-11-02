package com.cardashcam.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import com.cardashcam.app.demo.EngineDemoScreen
import com.cardashcam.app.poc.PocScreen
import com.cardashcam.app.ui.FoundationScreen
import com.cardashcam.app.ui.theme.CarDashCamTheme

/**
 * Main application entry point for the Android Mobile Dash Camera application.
 * Supports navigation between the Foundation screen, the P04 Camera Spike screen,
 * and the P05/P06 Live Recording & Segment Rotation Demo.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CarDashCamTheme {
                var currentScreen by remember { mutableStateOf("main") }

                when (currentScreen) {
                    "main" -> {
                        com.cardashcam.app.ui.recording.MainRecordingScreen(
                            onNavigateToLibrary = { currentScreen = "library" },
                            onNavigateToSettings = { currentScreen = "settings" }
                        )
                    }
                    "library" -> {
                        com.cardashcam.app.ui.library.VideoLibraryScreen(
                            onNavigateBack = { currentScreen = "main" }
                        )
                    }
                    "settings" -> {
                        com.cardashcam.app.ui.settings.SettingsScreen(
                            onNavigateBack = { currentScreen = "main" }
                        )
                    }
                    "demo" -> {
                        EngineDemoScreen(
                            onNavigateBack = { currentScreen = "main" }
                        )
                    }
                    "poc" -> {
                        PocScreen(
                            onNavigateBack = { currentScreen = "main" }
                        )
                    }
                    else -> {
                        FoundationScreen(
                            onLaunchDemo = { currentScreen = "main" },
                            onLaunchSpike = { currentScreen = "poc" }
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        com.cardashcam.app.power.AppForegroundTracker.onActivityStarted(this)
    }

    override fun onStop() {
        super.onStop()
        com.cardashcam.app.power.AppForegroundTracker.onActivityStopped(this)
    }
}
