package com.bncam.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bncam.ui.components.SettingLabel
import com.bncam.ui.components.SettingsInfoRow
import com.bncam.ui.components.SettingsRowShape

@Composable
fun SettingsScreen(
    activeProfileName: String,
    activeCaptureMode: String,
    onNavigateBack: () -> Unit,
    onNavigateToAppSettings: () -> Unit,
    onNavigateToViewfinderSettings: () -> Unit,
    onNavigateToLensSettings: () -> Unit,
    onNavigateToConfigSettings: () -> Unit,
    onNavigateToWatermarkSettings: () -> Unit,
    onNavigateToInfo: () -> Unit
) {
    val scrollState = rememberScrollState()

    Column(Modifier.settingsPage().verticalScroll(scrollState).padding(bottom = 32.dp)) {
        // ==========================================
        // HEADER: Windows Phone Stijl Titel
        // ==========================================
        Text(
            text = "Settings",
            color = Color.White,
            fontWeight = FontWeight.Light,
            fontSize = 56.sp, lineHeight = 62.sp,
            letterSpacing = (-1).sp,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp)
        )

        // ==========================================
        // KAART 1: Current setup
        // ==========================================
        SettingsCard(
            title = "Current setup",
            description = "Quick status only. Detailed controls stay inside their own pages."
        ) {
            SettingsInfoRow(label = "Active profile", value = activeProfileName)
            SettingsInfoRow(label = "Capture mode", value = activeCaptureMode)
        }

        // ==========================================
        // KAART 2: Camera setup
        // ==========================================
        SettingsCard(
            title = "Camera setup",
            description = "App preferences, viewfinder controls and lens configuration."
        ) {
            SettingsSubsectionItem(
                title = "App Settings",
                description = "Capture defaults, save behavior, and safe app-level choices.",
                onClick = onNavigateToAppSettings
            )
            SettingsSubsectionItem(
                title = "Viewfinder Settings",
                description = "Preview, composition guides, focus and exposure controls.",
                onClick = onNavigateToViewfinderSettings
            )
            SettingsSubsectionItem(
                title = "Lens Settings",
                description = "Visible lens IDs and per-lens configuration.",
                onClick = onNavigateToLensSettings
            )
        }

        // ==========================================
        // KAART 3: Library
        // ==========================================
        SettingsCard(
            title = "Library",
            description = "Profile transfer and watermark settings."
        ) {
            SettingsSubsectionItem(
                title = "Config settings",
                description = "Save or import a profile.",
                onClick = onNavigateToConfigSettings
            )
            SettingsSubsectionItem(
                title = "Watermark",
                description = "Signature and watermark options.",
                onClick = onNavigateToWatermarkSettings
            )
        }

        // ==========================================
        // KAART 4: About
        // ==========================================
        SettingsCard(
            title = "About",
            description = "Application information."
        ) {
            SettingsSubsectionItem(
                title = "Info",
                description = "BnCam version and description.",
                onClick = onNavigateToInfo
            )
        }
    }
}

/**
 * Een klikbare rij voor navigatie naar sub-pagina's met een pijltje.
 */
@Composable
fun SettingsSubsectionItem(
    title: String,
    description: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SettingsRowShape)
            .clickable { onClick() }
            .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        SettingLabel(title, description, Modifier.weight(1f))
        Icon(
            imageVector = Icons.Default.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.Gray,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}
