package com.bncam.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable

@Composable
fun InfoScreen(onNavigateBack: () -> Unit) {
    SettingsTopicScaffold("About", onNavigateBack) {
        SettingsCard("BnCam v1.0.0", "The ultimate custom camera engine.")
    }
}
