package com.bncam.ui.screens.settings.lens_profiles

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bncam.data.settings.BlackLevelSettingsStore
import com.bncam.data.settings.LensBlackLevelControlSettings
import com.bncam.data.settings.LensPhysicalNoiseModelSettings
import com.bncam.data.settings.LensWhiteLevelSettings
import com.bncam.data.settings.PhysicalNoiseModelSettingsStore
import com.bncam.data.settings.PhysicalNoiseModelUiPolicy
import com.bncam.data.settings.SettingsRepository
import com.bncam.data.settings.WhiteLevelModes
import com.bncam.data.settings.WhiteLevelPresets
import com.bncam.data.settings.WhiteLevelSettingsStore
import com.bncam.ui.components.AccentPistachio
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.components.SettingsInfoRow
import com.bncam.ui.components.SettingsRowShape
import com.bncam.ui.screens.settings.SettingsActionButton
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsDialog
import com.bncam.ui.screens.settings.SettingsOption
import com.bncam.ui.screens.settings.SettingsTopicScaffold
import com.bncam.ui.screens.settings.settingsFieldColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LensDetailScreen(
    lensId: String,
    initialProfileAmount: String,
    onProfileAmountChanged: (String) -> Unit,
    onNavigateToProfileList: (String) -> Unit,
    onNavigateToNoiseModel: () -> Unit = {},
    onNavigateToBlackLevel: () -> Unit = {},
    onNavigateToColorMatrix: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onNavigateToRawStreamBinding: () -> Unit = {},
    onNavigateBack: () -> Unit
) {
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    val settingsRepo = remember(context) { SettingsRepository(context) }
    val physicalNoiseStore = remember(context) { PhysicalNoiseModelSettingsStore(context) }
    val blackLevelStore = remember(context) { BlackLevelSettingsStore(context) }
    val whiteLevelStore = remember(context) { WhiteLevelSettingsStore(context) }
    val coroutineScope = rememberCoroutineScope()
    val hardwareSummary by produceState(
        initialValue = unavailableLensHardwareSummary(),
        context,
        lensId
    ) {
        value = withContext(Dispatchers.IO) { resolveLensHardwareSummary(context, lensId) }
    }

    var showAmountDialog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showWhiteLevelDialog by remember { mutableStateOf(false) }

    // Preview orientation is no longer a user calibration. Retire any previously persisted
    // per-lens rotation as soon as this hardware page is opened. At the same time materialize
    // the current v2 Noise Model / Black Level state so this overview never reports legacy UI state.
    LaunchedEffect(lensId, physicalNoiseStore, blackLevelStore, whiteLevelStore) {
        settingsRepo.setLensPreviewOrientationCorrection(lensId, "Auto")
        physicalNoiseStore.ensureMigrated(lensId)
        blackLevelStore.ensureMigrated(lensId)
        whiteLevelStore.ensureInitialized(lensId)
    }

    // Use the same authoritative profile-count value as the viewfinder and ProfileManager.
    val profileAmountValue by settingsRepo.getProfileCountFlow(lensId).collectAsStateWithLifecycle(
        initialValue = initialProfileAmount.toIntOrNull()?.coerceIn(1, 12) ?: 6
    )
    val profileAmount = profileAmountValue.toString()
    var profileAmountDraft by remember(profileAmount) { mutableStateOf(profileAmount) }

    val noiseModelSettings by physicalNoiseStore.settingsFlow(lensId)
        .collectAsStateWithLifecycle(initialValue = LensPhysicalNoiseModelSettings())
    val blackLevelSettings by blackLevelStore.settingsFlow(lensId)
        .collectAsStateWithLifecycle(initialValue = LensBlackLevelControlSettings())
    val whiteLevelSettings by whiteLevelStore.settingsFlow(lensId)
        .collectAsStateWithLifecycle(initialValue = LensWhiteLevelSettings())

    val colorMatrixMode by settingsRepo.getColorMatrixModeFlow(lensId)
        .collectAsStateWithLifecycle(initialValue = "System")

    SettingsTopicScaffold("Lens $lensId Calibration", onNavigateBack, scrollState) {
        SettingsCard(
            title = "Lens ID specifications",
            description = "Camera2-reported hardware details for this lens."
        ) {
            SettingsInfoRow("Hardware ID", lensId)
            hardwareSummary.logicalParentId?.let { parentId ->
                SettingsInfoRow("Logical parent", parentId)
            }
            SettingsInfoRow("Focal length", hardwareSummary.focalLengths)
            SettingsInfoRow("Sensor size", hardwareSummary.sensorSize)
            SettingsInfoRow("Active array", hardwareSummary.activeArray)
            SettingsInfoRow("Max output", hardwareSummary.maxOutput)
        }

        SettingsCard(title = "Profile settings", description = "Configure the profile list.") {
            SettingValueRow(
                title = "Amount of profiles",
                description = "Set how many profiles are available (1 - 12).",
                value = profileAmount,
                onClick = { showAmountDialog = true }
            )
            SettingValueRow(
                title = "Enter profile list",
                description = "Manage individual profiles for this lens.",
                value = "Open",
                onClick = { onNavigateToProfileList(lensId) }
            )
        }

        SettingsCard(
            title = "Lens hardware settings",
            description = "Per-lens sensor calibration and color transform settings."
        ) {
            SettingValueRow(
                title = "Noise model",
                description = "Per-lens physical sensor noise model, presets and manual S/O values.",
                value = PhysicalNoiseModelUiPolicy.summary(noiseModelSettings),
                onClick = onNavigateToNoiseModel
            )

            SettingValueRow(
                title = "Black level",
                description = "Floating-point developed-RAW black offsets. DNG metadata remains sensor truthful.",
                value = blackLevelSettings.summary(),
                onClick = onNavigateToBlackLevel
            )

            SettingValueRow(
                title = "White level",
                description = "RAW sensor saturation authority for developed RAW processing. Auto uses Camera2 metadata.",
                value = whiteLevelSettings.summary(),
                onClick = { showWhiteLevelDialog = true }
            )

            SettingValueRow(
                title = "Color matrix",
                description = "Sensor-to-RGB color transformation for this Lens ID.",
                value = colorMatrixMode,
                onClick = onNavigateToColorMatrix
            )
        }

        SettingsActionButton(standalone = true, destructive = true,
            text = "Reset lens hardware settings",
            onClick = { showResetConfirm = true }
        )
    }

    if (showWhiteLevelDialog) {
        WhiteLevelSelectionDialog(
            settings = whiteLevelSettings,
            onDismiss = { showWhiteLevelDialog = false },
            onSelectAuto = {
                coroutineScope.launch {
                    whiteLevelStore.set(
                        lensId,
                        whiteLevelSettings.copy(mode = WhiteLevelModes.AUTO)
                    )
                }
                showWhiteLevelDialog = false
            },
            onSelectManual = { whiteLevel ->
                coroutineScope.launch {
                    whiteLevelStore.set(
                        lensId,
                        LensWhiteLevelSettings(
                            mode = WhiteLevelModes.MANUAL,
                            manualWhiteLevel = whiteLevel
                        )
                    )
                }
                showWhiteLevelDialog = false
            }
        )
    }

    if (showAmountDialog) {
        ProfileAmountDialog(
            value = profileAmountDraft,
            onValueChange = { profileAmountDraft = it },
            onDismiss = {
                profileAmountDraft = profileAmount
                showAmountDialog = false
            },
            onConfirm = {
                val sanitized = profileAmountDraft.trim().toIntOrNull()
                    ?.coerceIn(1, 12)
                    ?.toString()
                    ?: profileAmount
                onProfileAmountChanged(sanitized)
                showAmountDialog = false
            }
        )
    }

    if (showResetConfirm) {
        SettingsDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Reset lens hardware settings?", color = Color.White) },
            text = {
                Text(
                    text = "Noise model, Black Level, White Level and other per-lens hardware calibration settings will return to their defaults.",
                    color = Color.Gray,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        coroutineScope.launch {
                            settingsRepo.resetLensHardwareSettings(lensId)
                            settingsRepo.setLensPreviewOrientationCorrection(lensId, "Auto")
                        }
                        showResetConfirm = false
                    }
                ) {
                    Text("Reset", color = Color(0xFFFF6B6B), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Cancel", color = Color.Gray)
                }
            }
        )
    }
}

@Composable
private fun WhiteLevelSelectionDialog(
    settings: LensWhiteLevelSettings,
    onDismiss: () -> Unit,
    onSelectAuto: () -> Unit,
    onSelectManual: (Int) -> Unit
) {
    val safe = settings.sanitized()
    SettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text("White Level", color = Color.White) },
        text = {
            Column {
                Text(
                    text = "Auto uses valid same-frame Camera2 dynamic white metadata when available, otherwise static sensor white metadata. Manual presets affect developed RAW processing only.",
                    color = Color.Gray,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                SettingsOption(
                    label = "Auto",
                    selected = safe.mode == WhiteLevelModes.AUTO,
                    onClick = onSelectAuto
                )
                WhiteLevelPresets.values.forEach { preset ->
                    SettingsOption(
                        label = preset.label,
                        selected = safe.mode == WhiteLevelModes.MANUAL &&
                            safe.manualWhiteLevel == preset.value,
                        onClick = { onSelectManual(preset.value) }
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.Gray)
            }
        }
    )
}

@Composable
private fun ProfileAmountDialog(
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    SettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text("Amount of profiles", color = Color.White) },
        text = {
            OutlinedTextField(
                shape = SettingsRowShape,
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = settingsFieldColors()
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Save", color = AccentPistachio, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.Gray)
            }
        }
    )
}

private data class LensHardwareSummary(
    val logicalParentId: String?,
    val focalLengths: String,
    val sensorSize: String,
    val activeArray: String,
    val maxOutput: String
)

private data class ResolvedLensCharacteristics(
    val logicalCameraId: String,
    val physicalCameraId: String?,
    val characteristics: CameraCharacteristics
)

private fun unavailableLensHardwareSummary() = LensHardwareSummary(
    logicalParentId = null,
    focalLengths = "Unavailable",
    sensorSize = "Unavailable",
    activeArray = "Unavailable",
    maxOutput = "Unavailable"
)

private fun resolveLensHardwareSummary(context: Context, lensId: String): LensHardwareSummary {
    val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val resolved = resolveLensCharacteristics(cameraManager, lensId)
        ?: return unavailableLensHardwareSummary()

    val chars = resolved.characteristics
    val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        ?.filter { it.isFinite() && it > 0f }
        ?.joinToString(" / ") { value -> String.format(java.util.Locale.US, "%.2f mm", value) }
        ?.takeIf { it.isNotBlank() }
        ?: "Unavailable"

    val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { size ->
        String.format(java.util.Locale.US, "%.2f × %.2f mm", size.width, size.height)
    } ?: "Unavailable"

    val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { rect ->
        "${rect.width()} × ${rect.height()}"
    } ?: "Unavailable"

    val maxOutput = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.let { map ->
        map.outputFormats
            .asSequence()
            .flatMap { format ->
                runCatching { map.getOutputSizes(format)?.asSequence() ?: emptySequence() }
                    .getOrDefault(emptySequence())
            }
            .filter { it.width > 0 && it.height > 0 }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?.let { "${it.width} × ${it.height}" }
    } ?: "Unavailable"

    return LensHardwareSummary(
        logicalParentId = resolved.physicalCameraId?.let { resolved.logicalCameraId },
        focalLengths = focalLengths,
        sensorSize = sensorSize,
        activeArray = activeArray,
        maxOutput = maxOutput
    )
}

private fun resolveLensCharacteristics(
    cameraManager: CameraManager,
    lensId: String
): ResolvedLensCharacteristics? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val parent = runCatching {
            cameraManager.cameraIdList
                .sorted()
                .firstNotNullOfOrNull { logicalId ->
                    val logicalChars = cameraManager.getCameraCharacteristics(logicalId)
                    if (logicalChars.physicalCameraIds.contains(lensId)) {
                        val physicalChars = runCatching {
                            cameraManager.getCameraCharacteristics(lensId)
                        }.getOrElse {
                            // Some HALs expose a physical ID only through its logical parent.
                            logicalChars
                        }
                        ResolvedLensCharacteristics(logicalId, lensId, physicalChars)
                    } else {
                        null
                    }
                }
        }.getOrNull()
        if (parent != null) return parent
    }

    return runCatching {
        ResolvedLensCharacteristics(
            logicalCameraId = lensId,
            physicalCameraId = null,
            characteristics = cameraManager.getCameraCharacteristics(lensId)
        )
    }.getOrNull()
}
