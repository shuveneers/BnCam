package com.bncam.ui.screens.settings.lens_profiles

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bncam.core.quality.PhotoControl
import com.bncam.core.quality.PhotoPage
import com.bncam.data.settings.SettingsRepository
import com.bncam.ui.components.SettingSliderRow
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.screens.settings.SettingsCard
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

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
                        val flow = remember(id, control) { repo.getProfileFloat(id, control.key, 0f) }
                        val stored by flow.collectAsStateWithLifecycle(initialValue = 0f)
                        val binding = rememberOptimisticPersistedBinding(
                            stableKey = "$id:${control.key}",
                            authoritativeValue = control.safe(stored),
                            persist = { repo.setProfileFloatOverride(id, control.key, it) }
                        )
                        SettingSliderRow(
                            enabled = control != PhotoControl.SATURATION || com.bncam.core.quality.PROFILE_SATURATION_ENABLED,
                            title = control.title, description = control.hint,
                            value = binding.value, valueRange = control.minimum..1f,
                            valueFormatter = { String.format(Locale.US, if (control.gain) "%.2f" else "%+.2f", it) },
                            onValueChange = { binding.update((control.safe(it) * 100f).roundToInt() / 100f) },
                            onResetValue = if (control == PhotoControl.SATURATION && !com.bncam.core.quality.PROFILE_SATURATION_ENABLED) null else ({ binding.update(0f) })
                        )
                    }
                }
        }
        ResetPageToDefaultValuesButton { scope.launch { repo.resetPhotographic(id, page) } }
        SettingValueRow(
            title = "Reset all photographic adjustments",
            description = "Reset Light, Color, Detail and Effects.",
            value = "Reset", onClick = { confirm = true }
        )
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Reset all photographic adjustments?") },
        text = { Text("This resets all four pages for this profile. Capture and calibration are preserved.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            scope.launch { repo.resetPhotographic(id) }
        }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}
