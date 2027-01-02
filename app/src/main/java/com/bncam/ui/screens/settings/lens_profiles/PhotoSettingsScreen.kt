package com.bncam.ui.screens.settings.lens_profiles

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bncam.core.capture.SupportFramePolicy
import com.bncam.core.engine.CaptureStrategy
import com.bncam.core.quality.PhotoControl
import com.bncam.core.quality.PhotoPage
import com.bncam.data.settings.SettingsRepository
import com.bncam.ui.components.SettingSliderRow
import com.bncam.ui.screens.settings.SettingsActionButton
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsDialog
import com.bncam.ui.screens.settings.SettingsTopicScaffold
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
fun PhotoSettingsScreen(lensId: String, profileIndex: Int, page: PhotoPage, onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val repo = remember(context) { SettingsRepository(context) }
    val id = "${lensId}_profile_$profileIndex"
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    SettingsTopicScaffold(page.title, onNavigateBack) {
        SettingsCard(page.title, "Stored for this profile. Temporary camera adjustments are separate.") {
            PhotoControl.entries.filter { it.page == page }.sortedBy { if (it == PhotoControl.SATURATION) -1 else it.ordinal }
                .forEach { control ->
                    key(id, control) {
                        val flow = remember(id, control) { repo.getProfileFloat(id, control.key, control.defaultStrength) }
                        val stored by flow.collectAsStateWithLifecycle(initialValue = control.defaultStrength)
                        val binding = rememberOptimisticPersistedBinding(
                            stableKey = "$id:${control.key}",
                            authoritativeValue = control.safe(stored),
                            persist = { repo.setProfileFloatOverride(id, control.key, it) }
                        )
                        SettingSliderRow(
                            enabled = control != PhotoControl.SATURATION || com.bncam.core.quality.PROFILE_SATURATION_ENABLED,
                            title = control.title, description = control.hint,
                            value = control.sliderValue(binding.value), valueRange = control.minimum..1f,
                            valueFormatter = {
                                when {
                                    control == PhotoControl.TONE && it <= -1f -> "-1.00 (Off)"
                                    control == PhotoControl.TONE && kotlin.math.abs(it) < .005f -> "0.00"
                                    else -> String.format(Locale.US, if (control.gain) "%.2f" else "%+.2f", it)
                                }
                            },
                            onValueChange = { binding.update(control.strengthAt((it * 100f).roundToInt() / 100f)) },
                            onResetValue = if (control == PhotoControl.SATURATION && !com.bncam.core.quality.PROFILE_SATURATION_ENABLED) null else ({ binding.update(control.defaultStrength) })
                        )
                    }
                }
            if (page == PhotoPage.LIGHT) {
                val mode by remember(id) { repo.getProfileCaptureModeFlow(id) }
                    .collectAsStateWithLifecycle(initialValue = null)
                if (mode == CaptureStrategy.SINGLE_FRAME_ZSL) {
                    val enabled by remember(id) { repo.getProfileString(id, SupportFramePolicy.ENABLE, "Disabled") }
                        .collectAsStateWithLifecycle(initialValue = "Disabled")
                    ChoiceSettingRow("Use support frame",
                        "Single RAW only. Uses local corrections in the DNG and JPEG. Hold still until capture finishes.",
                        enabled, listOf("Disabled", "Enabled"),
                        onSelected = { scope.launch { repo.setProfileString(id, SupportFramePolicy.ENABLE, it) } })
                    if (enabled == "Enabled") {
                        val bias by remember(id) { repo.getProfileString(id, SupportFramePolicy.BIAS, "Auto") }
                            .collectAsStateWithLifecycle(initialValue = "Auto")
                        ChoiceSettingRow("Supportive frame bias",
                            "Shadow restores texture and sharpness. Clipping restores color and light in highlights. +1 requests both. Auto chooses one.",
                            bias, SupportFramePolicy.choices,
                            onSelected = { scope.launch { repo.setProfileString(id, SupportFramePolicy.BIAS, it) } })
                    }
                }
            }
        }
        ResetPageToDefaultValuesButton { scope.launch { repo.resetPhotographic(id, page) } }
        SettingsActionButton("Reset all photographic adjustments", standalone = true, destructive = true) {
            confirm = true
        }
    }
    if (confirm) SettingsDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Reset all photographic adjustments?") },
        text = { Text("This resets Light, Color, Detail and Effects for this profile. Capture and calibration are preserved.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            scope.launch { repo.resetPhotographic(id) }
        }) { Text("Reset", color = Color(0xFFFF6B6B)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel", color = Color.Gray) } }
    )
}
