package com.bncam.ui.screens.settings.lens_profiles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bncam.core.capture.FrameCapacityPolicy
import com.bncam.core.capture.FrameOrigin
import com.bncam.data.profile.SettingImpact
import com.bncam.data.settings.DngSourcePolicy
import com.bncam.data.settings.OutputModeDngConfig
import com.bncam.data.settings.OutputModeSettings
import com.bncam.data.settings.SettingsRepository
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.components.SettingsRowShape
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsDialogColor
import com.bncam.ui.screens.settings.SettingsTopicScaffold
import com.bncam.ui.screens.settings.settingsFieldColors
import kotlinx.coroutines.launch

@Composable
fun OutputModeSettingsScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val settingsRepo = remember(context) { SettingsRepository(context) }
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val outputModeSettings by settingsRepo.getOutputModeSettingsFlow().collectAsState(initial = OutputModeSettings())

    SettingsTopicScaffold("App DNG Fusion Settings", onNavigateBack, scrollState) {
        Text(
            text = "Application-level DNG fusion settings per output mode. Independent from ISP profiles.",
            color = Color.Gray,
            fontSize = 12.sp,
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        )

        // --- MODE 1: JPEG ONLY ---
        SettingsCard(
            title = "JPEG Output Mode",
            description = "Single or multi-frame JPEG capture. DNG fusion controls do not apply."
        ) {
            Text(
                text = "JPEG processing frame counts and base-frame bias are controlled by the active per-lens ISP profile in Group A.",
                color = Color.LightGray,
                fontSize = 13.sp
            )
        }

        // --- MODE 2: RAW + JPEG ---
        SettingsCard(
            title = "RAW + JPEG Output Mode",
            description = "Master DNG frame count and RAW fusion policy."
        ) {
            DngModeControlSection(
                config = outputModeSettings.rawPlusJpeg,
                onConfigChanged = { updated ->
                    coroutineScope.launch {
                        settingsRepo.setOutputModeSettings(
                            outputModeSettings.copy(rawPlusJpeg = updated, rawOnly = updated)
                        )
                    }
                }
            )
        }

        // --- MODE 3: RAW ONLY ---
        SettingsCard(
            title = "RAW-only Output Mode",
            description = "Standalone RAW capture master DNG fusion settings."
        ) {
            DngModeControlSection(
                config = outputModeSettings.rawOnly,
                onConfigChanged = { updated ->
                    coroutineScope.launch {
                        settingsRepo.setOutputModeSettings(
                            outputModeSettings.copy(rawOnly = updated, rawPlusJpeg = updated)
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun DngModeControlSection(
    config: OutputModeDngConfig,
    onConfigChanged: (OutputModeDngConfig) -> Unit
) {
    val maxDngMaster = FrameCapacityPolicy.maximumDngMasterFrames(FrameOrigin.RAW10)
    val effectiveDng = if (config.dngSourcePolicy == DngSourcePolicy.ANCHOR_RAW) 1 else config.dngMasterFrameCount.coerceIn(1, maxDngMaster)
    val reason = if (config.dngMasterFrameCount > maxDngMaster) {
        "Clamped to runtime safe maximum $maxDngMaster"
    } else "Configured count within limit"

    var expandedPolicy by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Box {
            SettingValueRow(
                title = "DNG Source Policy",
                description = if (config.dngSourcePolicy == DngSourcePolicy.ANCHOR_RAW) "Single frame RAW" else "Multi-frame fused RAW",
                value = config.dngSourcePolicy.name
            ) { expandedPolicy = true }

            DropdownMenu(
                expanded = expandedPolicy,
                onDismissRequest = { expandedPolicy = false },
                modifier = Modifier.background(SettingsDialogColor)
            ) {
                DngSourcePolicy.values().forEach { policy ->
                    DropdownMenuItem(
                        text = { Text(policy.name, color = Color.White) },
                        onClick = {
                            onConfigChanged(config.copy(dngSourcePolicy = policy))
                            expandedPolicy = false
                        }
                    )
                }
            }
        }
        ImpactBadge(if (config.dngSourcePolicy == DngSourcePolicy.FUSED_RAW) SettingImpact.MASTER_DNG_PIXELS else SettingImpact.DNG_METADATA)
        Spacer(modifier = Modifier.height(16.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
            Text("Configured DNG Master Frames", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                text = "Configured: ${config.dngMasterFrameCount}  |  Runtime Max: $maxDngMaster  |  Effective: $effectiveDng",
                color = Color.Gray,
                fontSize = 12.sp
            )
            Text(text = "Resolution Reason: $reason", color = Color.Gray, fontSize = 12.sp)
            Spacer(modifier = Modifier.height(4.dp))
            ImpactBadge(SettingImpact.MASTER_DNG_FRAME_SELECTION)

            OutlinedTextField(
                shape = SettingsRowShape,
                value = config.dngMasterFrameCount.toString(),
                onValueChange = { str ->
                    str.toIntOrNull()?.let { count -> onConfigChanged(config.copy(dngMasterFrameCount = count.coerceIn(1, 25))) }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = settingsFieldColors()
            )
        }
    }
}

@Composable
private fun ImpactBadge(impact: SettingImpact) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(SettingsDialogColor)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(text = impact.dutchBadge, color = Color.LightGray, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}
