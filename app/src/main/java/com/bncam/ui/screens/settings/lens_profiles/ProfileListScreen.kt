package com.bncam.ui.screens.settings.lens_profiles

import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsTopicScaffold

@Composable
fun ProfileListScreen(
    lensId: String,
    profileCount: Int,
    savedProfileNames: Map<String, String>, // DIT WAS DE MISSENDE PARAMETER!
    onNavigateToProfileDetail: (String, Int) -> Unit,
    onNavigateBack: () -> Unit
) {
    val scrollState = rememberScrollState()

    SettingsTopicScaffold("Profile list", onNavigateBack, scrollState) {
        // ==========================================
        // KAART: Visible profiles
        // ==========================================
        SettingsCard(
            title = "Visible profiles",
            description = "Manage up to 12 profiles for this lens. Profiles beyond the active count ($profileCount) are locked."
        ) {
            // We laten altijd alle 12 slots zien, maar locken degenen die buiten de count vallen
            for (i in 1..12) {
                val isLocked = i > profileCount
                val profileId = "${lensId}_profile_$i"

                // Haal de opgeslagen naam op, of gebruik de standaard "Profile X"
                val profileName = savedProfileNames[profileId] ?: "Profile $i"

                SettingValueRow(
                    title = profileName,
                    description = if (isLocked) "Locked (Increase count in lens settings)" else "Configure shooting mode and processing.",
                    value = if (isLocked) "Locked" else "Setup",
                    enabled = !isLocked
                ) { onNavigateToProfileDetail(profileId, i) }
            }
        }
    }
}
