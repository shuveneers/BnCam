package com.bncam.ui.screens.settings.lens_profiles

import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bncam.core.quality.AwbCalibrationImportParser
import com.bncam.data.settings.AwbCoefficientUiMapping
import com.bncam.data.settings.BnCamAwbPreset
import com.bncam.data.settings.BnCamAwbPresetCatalog
import com.bncam.data.settings.BnCamAwbPresetGroup
import com.bncam.data.settings.LensAwbCalibrationModes
import com.bncam.data.settings.LensAwbCalibrationSettings
import com.bncam.data.settings.LensAwbGreenSplitModes
import com.bncam.data.settings.ProfileAwbCalibrationSettingsStore
import com.bncam.ui.components.SettingSliderRow
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.screens.settings.SettingsActionButton
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsDialog
import com.bncam.ui.screens.settings.SettingsOption
import com.bncam.ui.screens.settings.SettingsOptionGroup
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ProfileAwbSection(profileId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { ProfileAwbCalibrationSettingsStore(context) }

    LaunchedEffect(profileId, store) { store.ensureInitialized(profileId) }

    val authoritative by store.settingsFlow(profileId).collectAsStateWithLifecycle(
        initialValue = LensAwbCalibrationSettings()
    )
    val binding = rememberOptimisticPersistedBinding(
        stableKey = "$profileId:awb_profile_v3",
        authoritativeValue = authoritative,
        persist = { store.set(profileId, it) }
    )
    val settings = binding.value.sanitized()
    var showPresetPicker by remember(profileId) { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                        }
                        ?.takeIf { it.isNotBlank() }
                        ?: "Imported AWB"
                    val text = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalArgumentException("Could not read selected AWB file.")
                    val parsed = AwbCalibrationImportParser.parse(text, displayName)
                    if (parsed.points.size < 2) {
                        throw IllegalArgumentException(parsed.warnings.joinToString().ifBlank { "No valid RG/BG calibration points." })
                    }
                    settings.copy(
                        mode = LensAwbCalibrationModes.CUSTOM_IMPORT,
                        importedName = displayName.substringBeforeLast('.').take(120),
                        importedFormat = parsed.format,
                        customPoints = parsed.points,
                        importedGrGbRatio = parsed.grGbRatio
                    ).sanitized()
                }
            }.onSuccess { imported ->
                binding.update(imported)
                Toast.makeText(context, "Imported ${imported.importedName}", Toast.LENGTH_SHORT).show()
            }.onFailure { failure ->
                Toast.makeText(
                    context,
                    "AWB import failed: ${failure.message ?: failure.javaClass.simpleName}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    SettingsCard(
        title = "AWB profile response",
        description = "Profile-owned white-balance response. Auto remains scene-adaptive; presets and trims deliberately shape the developed preview/JPEG colour response."
    ) {
        ChoiceSettingRow(
            title = "Calibration source",
            description = "Auto follows the active scene. BnCam Preset changes the developed illuminant response. Custom Import uses a user-supplied RG/BG response.",
            value = settings.mode,
            options = listOf(
                LensAwbCalibrationModes.AUTO,
                LensAwbCalibrationModes.BNCAM_PRESET,
                LensAwbCalibrationModes.CUSTOM_IMPORT
            ),
            onSelected = { binding.update(settings.copy(mode = it)) }
        )

        SettingSliderRow(
            title = "R/G trim",
            description = "Signed profile trim. 0.00 is neutral; -1.00..0.00 maps to 0.25..1.00 and 0.00..+1.00 maps to 1.00..5.00 internally.",
            value = AwbCoefficientUiMapping.toSigned(settings.rgCoefficient),
            valueRange = -1.00f..1.00f,
            valueFormatter = { String.format(Locale.US, "%.2f", it) },
            onValueChange = {
                binding.update(settings.copy(rgCoefficient = AwbCoefficientUiMapping.fromSigned(it)))
            }
        )
        SettingSliderRow(
            title = "B/G trim",
            description = "Signed profile trim. 0.00 is neutral; -1.00..0.00 maps to 0.25..1.00 and 0.00..+1.00 maps to 1.00..5.00 internally.",
            value = AwbCoefficientUiMapping.toSigned(settings.bgCoefficient),
            valueRange = -1.00f..1.00f,
            valueFormatter = { String.format(Locale.US, "%.2f", it) },
            onValueChange = {
                binding.update(settings.copy(bgCoefficient = AwbCoefficientUiMapping.fromSigned(it)))
            }
        )
    }

    if (settings.mode == LensAwbCalibrationModes.BNCAM_PRESET) {
        val selected = BnCamAwbPresetCatalog.byId(settings.presetId) ?: BnCamAwbPresetCatalog.all.first()
        SettingsCard(
            title = "BnCam AWB preset",
            description = "Profile tone presets relative to exact-frame Camera2 AWB. Strength 0.00 returns to the Auto baseline; 1.00 applies the full restrained preset tone."
        ) {
            SettingValueRow(
                title = "AWB preset",
                description = selected.description,
                value = selected.name,
                onClick = { showPresetPicker = true }
            )
            SettingSliderRow(
                title = "Preset strength",
                description = "0.00 = exact-frame Auto/Camera2 white-balance baseline. 1.00 = full preset tone. Manual R/G and B/G trims remain independent.",
                value = settings.presetStrength,
                valueRange = 0.00f..1.00f,
                valueFormatter = { String.format(Locale.US, "%.2f", it) },
                onValueChange = { binding.update(settings.copy(presetStrength = it)) }
            )
        }
    }

    if (settings.mode == LensAwbCalibrationModes.CUSTOM_IMPORT) {
        SettingsCard(
            title = "Custom calibration",
            description = "Import a text calibration containing paired RG/BG points and, optionally, a Gr/Gb value."
        ) {
            SettingValueRow(
                title = "Imported calibration",
                description = "At least two paired RG/BG points are required.",
                value = if (settings.customPoints.size >= 2) {
                    "${settings.importedName.ifBlank { "Imported" }} · ${settings.customPoints.size} pts"
                } else "Not configured",
                onClick = { importLauncher.launch(arrayOf("text/plain", "text/*", "application/octet-stream")) }
            )
            SettingsActionButton("Import AWB calibration",
                onClick = { importLauncher.launch(arrayOf("text/plain", "text/*", "application/octet-stream")) },
            )
        }
    }

    SettingsCard(
        title = "G1/G2 sensor calibration",
        description = "Technical Bayer green-site response stored with this profile. This is not a green/magenta creative tint control."
    ) {
        ChoiceSettingRow(
            title = "G1/G2 authority",
            description = "Auto preserves exact-frame green balance. Manual applies the requested sensor-site ratio before demosaic.",
            value = settings.greenSplitMode,
            options = listOf(LensAwbGreenSplitModes.AUTO, LensAwbGreenSplitModes.MANUAL),
            onSelected = { binding.update(settings.copy(greenSplitMode = it)) }
        )
        if (settings.greenSplitMode == LensAwbGreenSplitModes.MANUAL) {
            SettingSliderRow(
                title = "Gr / Gb ratio",
                description = "Sensor calibration ratio. 1.0000 is neutral; CFA mapping happens at runtime.",
                value = settings.manualGrGbRatio,
                valueRange = 0.80f..1.20f,
                valueFormatter = { String.format(Locale.US, "%.4f", it) },
                onValueChange = { binding.update(settings.copy(manualGrGbRatio = it)) }
            )
        } else {
            SettingValueRow(
                title = "Green-site source",
                description = "Auto uses exact-frame Camera2 green gains unless an imported calibration provides a valid ratio.",
                value = settings.importedGrGbRatio?.let { String.format(Locale.US, "%.4f", it) } ?: "Frame metadata",
                onClick = null
            )
        }
    }

    if (showPresetPicker) {
        AwbPresetPickerDialog(
            selectedPresetId = settings.presetId,
            onDismiss = { showPresetPicker = false },
            onSelected = { preset ->
                binding.update(settings.copy(presetId = preset.id))
                showPresetPicker = false
            }
        )
    }
}

@Composable
private fun AwbPresetPickerDialog(
    selectedPresetId: Int,
    onDismiss: () -> Unit,
    onSelected: (BnCamAwbPreset) -> Unit
) {
    SettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text("AWB preset", color = Color.White) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                BnCamAwbPresetGroup.entries.forEach { group ->
                    SettingsOptionGroup(group.sectionTitle)
                    BnCamAwbPresetCatalog.inGroup(group).forEach { preset ->
                        SettingsOption(
                            label = preset.name,
                            selected = preset.id == selectedPresetId,
                            description = preset.description
                        ) { onSelected(preset) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = Color.Gray) }
        }
    )
}
