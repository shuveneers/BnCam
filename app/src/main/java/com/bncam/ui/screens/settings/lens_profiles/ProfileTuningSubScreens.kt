package com.bncam.ui.screens.settings.lens_profiles

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bncam.BuildConfig
import com.bncam.core.capture.FrameCapacityPolicy
import com.bncam.core.capture.FrameOrigin
import com.bncam.core.engine.CaptureStrategy
import com.bncam.core.quality.DemosaicMode
import com.bncam.core.quality.LibpatcherProfileResolver
import com.bncam.core.quality.SpectraProfileCharacterValues
import com.bncam.core.quality.SpectraProfileCharacters
import com.bncam.core.quality.SpectraProfileDefaults
import com.bncam.core.quality.SpectraProfileState
import com.bncam.ui.screens.settings.SettingsSelectionDialog
import androidx.compose.runtime.saveable.rememberSaveable
import com.bncam.data.profile.BncProfileCodec
import com.bncam.data.profile.BncProfileDeviceCapabilities
import com.bncam.data.settings.CaptureSettingKeys
import com.bncam.data.settings.ProfileDetailDefaults
import com.bncam.data.settings.ProfileIspKeys
import com.bncam.data.settings.SettingsRepository
import com.bncam.ui.components.SettingSliderRow
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsTopicScaffold
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun OriginalSettingsScreen(lensId: String, profileIndex: Int, onNavigateBack: () -> Unit) {
    val profileId = "${lensId}_profile_$profileIndex"
    val context = LocalContext.current
    val repo = remember(context) { SettingsRepository(context) }
    val scope = rememberCoroutineScope()
    val captureMode by repo.getProfileCaptureModeFlow(profileId)
        .collectAsStateWithLifecycle(initialValue = CaptureStrategy.SINGLE_FRAME_ZSL)
    val frameSource by repo.getProfileFrameSourceFlow(profileId)
        .collectAsStateWithLifecycle(initialValue = "YUV")
    val raw = frameSource == "RAW10" || frameSource == "RAW_SENSOR"

    SettingsTopicScaffold("Original settings", onNavigateBack) {
        CaptureExposureSection(profileId)
        if (captureMode == CaptureStrategy.MULTI_FRAME_ZSL) {
            FusionSection(repo, profileId, frameSource)
        }
        if (raw) {
            val stored by repo.getProfileString(profileId, DemosaicMode.PROFILE_KEY, DemosaicMode.DEFAULT.displayName)
                .collectAsStateWithLifecycle(initialValue = DemosaicMode.DEFAULT.displayName)
            SettingsCard("RAW Processing", "Bayer reconstruction for $frameSource.") {
                ChoiceSettingRow(
                    title = "Demosaic",
                    description = "Auto Hybrid selects the algorithm from the scene.",
                    value = DemosaicMode.forProfile(stored).displayName,
                    options = DemosaicMode.USER_ORDER.map { it.displayName },
                    onSelected = { scope.launch { repo.setProfileStringOverride(profileId, DemosaicMode.PROFILE_KEY, it) } }
                )
            }
            DenoiseSection(repo, profileId)
        }
        ProfileAwbSection(profileId)
        SettingsCard("Sharpness & Detail", "JPEG processing. The RAW viewfinder does not simulate final sharpening.") {
            ProfileSignedSlider(
                repo = repo,
                profileId = profileId,
                key = ProfileIspKeys.DETAIL_SHARPENING_AMOUNT,
                title = "Global Sharpness",
                description = "Standalone signed global sharpness. -1.00 is deliberately very soft, 0.00 is exact neutral/identity, and +1.00 is deliberately very sharp. The full range is intended to be clearly visible.",
                defaultValue = ProfileDetailDefaults.AMOUNT,
                formatter = { value -> String.format(Locale.US, "%+.2f", value) }
            )
            ProfileRangeSlider(
                repo = repo,
                profileId = profileId,
                key = ProfileIspKeys.DETAIL_SHARPENING_EDGE,
                title = "Edge",
                description = "Standalone signed structural-edge transition control. -1.00 broadens/smooths qualified contour transitions, 0.00 preserves the natural transition, and +1.00 compresses them into a sharper edge. Neighbour reconstruction suppresses halos/double lines; detected text is excluded.",
                defaultValue = ProfileDetailDefaults.EDGE_SHARPNESS,
                valueRange = -1f..1f,
                formatter = { value -> String.format(Locale.US, "%+.2f", value) }
            )
            ProfileRangeSlider(
                repo = repo,
                profileId = profileId,
                key = ProfileIspKeys.DETAIL_SHARPENING_ANTI_ZIPPER,
                title = "Anti-zipper",
                description = "Detects alternating light and dark pixels along edges and thin lines. 0 turns repair off. Higher values allow stronger correction where a pattern is detected. Clean edges stay untouched.",
                defaultValue = ProfileDetailDefaults.ANTI_ZIPPER,
                valueRange = 0f..1f,
                formatter = { value -> String.format(Locale.US, "%.2f", value) }
            )
            ProfileRangeSlider(
                repo = repo,
                profileId = profileId,
                key = ProfileIspKeys.DETAIL_SHARPENING_DETAIL,
                title = "Detail",
                description = "Standalone signed microdetail control. It targets credible fine texture plus narrow natural ridges/creases such as hair, fabric structure, petal veins/seams and fine material grooves. -1.00 reduces them, 0.00 is neutral, and +1.00 enhances them; text and broad structural contours are excluded.",
                defaultValue = ProfileDetailDefaults.DETAIL,
                valueRange = -1f..1f,
                formatter = { value -> String.format(Locale.US, "%+.2f", value) }
            )
            ProfileRangeSlider(
                repo = repo,
                profileId = profileId,
                key = ProfileIspKeys.DETAIL_SHARPENING_LEGIBILITY,
                title = "Legibility",
                description = "Text/glyph-only sharpness ownership. -1.00 softens detected letter and symbol strokes, 0.00 preserves their natural transition, and +1.00 sharpens/compresses those strokes. Detected text is excluded from Edge, Detail and Global Sharpness to prevent stacking.",
                defaultValue = ProfileDetailDefaults.LEGIBILITY,
                valueRange = -1f..1f,
                formatter = { value -> String.format(Locale.US, "%+.2f", value) }
            )
        }
        SettingsCard("Verified Image Adjustments", "Applies to rendered images. Sensor samples stay unchanged.") {
            ProfileSignedSlider(
                repo = repo, profileId = profileId,
                key = ProfileIspKeys.PRESENCE_SATURATION,
                enabled = com.bncam.core.quality.PROFILE_SATURATION_ENABLED,
                title = "Saturation",
                description = "Adjust color intensity. −1.00 preserves the original color, 0.00 applies the former +0.50 setting."
            )
        }
        JpegSection(repo, profileId)
        ResetPageToDefaultValuesButton {
            scope.launch { repo.resetOriginalSettings(profileId) }
        }
    }
}

@Composable
private fun DenoiseSection(repo: SettingsRepository, profileId: String) {
    val stored by remember(repo, profileId) { repo.spectraFlow(profileId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val binding = rememberOptimisticPersistedBinding(
        stableKey = "$profileId:spectra",
        authoritativeValue = stored ?: return,
        persist = { state ->
            val values = state.values
            repo.setProfileOverrideBatch(
                profileId = profileId,
                intValues = mapOf(ProfileIspKeys.SPECTRA_ENABLED to if (state.enabled) 1 else 0),
                floatValues = mapOf(
                    ProfileIspKeys.SPECTRA_LUMA to values.luma,
                    ProfileIspKeys.SPECTRA_CHROMA to values.chroma,
                    ProfileIspKeys.SPECTRA_DETAIL to values.detailProtection,
                    ProfileIspKeys.SPECTRA_LOW_FREQUENCY to values.lowFrequency
                )
            )
        }
    )
    val state = binding.value
    val neuralEnabled = state.enabled
    val values = state.values
    val neuralCharacter = SpectraProfileCharacters.infer(values)
    var choose by remember(profileId) { mutableStateOf(false) }
    var previous by rememberSaveable(profileId) { mutableStateOf<FloatArray?>(null) }
    fun apply(next: SpectraProfileState) {
        if (values != next.values && values != SpectraProfileDefaults.values()) previous = values.array()
        binding.update(next)
    }

    SettingsCard(
        title = "Neural Denoise",
        description = "Spectra adapts to the noise measured for this lens. Switching it on starts all four controls at zero. Choose a preset or fine-tune the result."
    ) {
        ChoiceSettingRow(
            title = "Spectra",
            description = "At zero, gentle cleanup is active. Off bypasses neural denoising.",
            value = if (neuralEnabled) "On" else "Off",
            options = listOf("Off", "On"),
            onSelected = { apply(state.toggle(it == "On")) }
        )
        if (neuralEnabled) {
            SettingValueRow(
                title = "Preset",
                description = SpectraProfileCharacters.byName(neuralCharacter)?.description
                    ?: "Your own mix. Choose Base to return all controls to zero.",
                value = neuralCharacter
            ) { choose = true }
            if (choose) {
                SettingsSelectionDialog(
                    title = "Spectra preset",
                    options = SpectraProfileCharacters.names,
                    value = neuralCharacter,
                    label = { it },
                    onDismiss = { choose = false },
                    onSelected = { name ->
                        SpectraProfileCharacters.byName(name)?.let { apply(state.copy(values = it.values)) }
                    }
                )
            }
            previous?.let { saved ->
                val backup = SpectraProfileCharacterValues(saved[0], saved[1], saved[2], saved[3])
                if (backup != values) {
                    SettingValueRow("Previous settings", SpectraProfileCharacters.infer(backup), "Restore") {
                        previous = null
                        binding.update(state.copy(values = backup))
                    }
                }
            }
            SpectraSlider("Luma", "Reduce grain in light and dark areas.",
                values.luma, SpectraProfileDefaults.LUMA) {
                binding.update(state.copy(values = values.copy(luma = it)))
            }
            SpectraSlider("Chroma", "Reduce coloured speckles while keeping colour boundaries distinct.",
                values.chroma, SpectraProfileDefaults.CHROMA) {
                binding.update(state.copy(values = values.copy(chroma = it)))
            }
            SpectraSlider("Detail Protection", "Keep fine textures. Higher settings also protect edges between colours.",
                values.detailProtection, SpectraProfileDefaults.DETAIL_PROTECTION) {
                binding.update(state.copy(values = values.copy(detailProtection = it)))
            }
            SpectraSlider("Low Frequency Cleanup", "Reduce broad patches and uneven colour in shadows.",
                values.lowFrequency, SpectraProfileDefaults.LOW_FREQUENCY) {
                binding.update(state.copy(values = values.copy(lowFrequency = it)))
            }
        }
    }
}

@Composable
private fun SpectraSlider(title: String, description: String, value: Float, zero: Float, update: (Float) -> Unit) {
    SettingSliderRow(
        title = title, description = description, value = value, valueRange = -1f..1f,
        onValueChange = { update((it * 100f).roundToInt().coerceIn(-100, 100) / 100f) },
        valueFormatter = { if (it == zero) "0.00" else String.format(Locale.US, "%+.2f", it) },
        onResetValue = { if (value != zero) update(zero) }
    )
}

@Composable
private fun FusionSection(repo: SettingsRepository, profileId: String, frameSource: String) {
    val scope = rememberCoroutineScope()
    val jpegFusionFramesYuv by repo.getProfileMultiFrameFusionFramesYuvFlow(profileId)
        .collectAsStateWithLifecycle(initialValue = 8)
    val jpegFusionFramesRaw10 by repo.getProfileMultiFrameFusionFramesRaw10Flow(profileId)
        .collectAsStateWithLifecycle(initialValue = 8)
    val jpegFusionFramesRawSensor by repo.getProfileMultiFrameFusionFramesRawSensorFlow(profileId)
        .collectAsStateWithLifecycle(initialValue = 5)
    val origin = FrameOrigin.parse(frameSource)
    val currentFusionFrames = when (frameSource) {
        "RAW10" -> jpegFusionFramesRaw10
        "RAW_SENSOR" -> jpegFusionFramesRawSensor
        else -> jpegFusionFramesYuv
    }
    val maxFusionFrames = FrameCapacityPolicy.maximumProcessingFrames(origin)
    SettingsCard("Frame counts", "JPEG fusion frame count for this profile. DNG master-frame count is owned by App Settings → Output.") {
        SettingSliderRow(
            title = "Fusion frame count",
            description = "$frameSource range: 2–$maxFusionFrames frames. These frames build the computational master used for JPEG rendering.",
            value = currentFusionFrames.toFloat(),
            valueRange = 2f..maxFusionFrames.toFloat(),
            onValueChange = { value ->
                val next = value.roundToInt().coerceIn(2, maxFusionFrames)
                scope.launch {
                    when (frameSource) {
                        "RAW10" -> repo.setProfileMultiFrameFusionFramesRaw10(profileId, next)
                        "RAW_SENSOR" -> repo.setProfileMultiFrameFusionFramesRawSensor(profileId, next)
                        else -> repo.setProfileMultiFrameFusionFramesYuv(profileId, next)
                    }
                }
            },
            valueFormatter = { it.roundToInt().toString() }
        )
    }
}

@Composable
private fun JpegSection(repo: SettingsRepository, profileId: String) {
    val overridden by repo.isProfileOverrideFlow(profileId, CaptureSettingKeys.JPEG_QUALITY)
        .collectAsStateWithLifecycle(initialValue = false)
    val stored by repo.getProfileInt(profileId, CaptureSettingKeys.JPEG_QUALITY, 98)
        .collectAsStateWithLifecycle(initialValue = 98)
    val binding = rememberOptimisticPersistedBinding(
        stableKey = "$profileId:jpeg_quality",
        authoritativeValue = if (overridden) stored.coerceIn(80, 100) else 98,
        persist = { repo.setProfileIntOverride(profileId, CaptureSettingKeys.JPEG_QUALITY, it.coerceIn(80, 100)) }
    )
    SettingsCard("JPEG", "Output settings owned by this profile.") {
        SettingSliderRow(
            title = "JPEG quality",
            description = "Final JPEG encoder quality. 98 is the default; 100 is the encoder's maximum quality setting, not a lossless format.",
            value = binding.value.toFloat(),
            valueRange = 80f..100f,
            onValueChange = { binding.update(it.roundToInt().coerceIn(80, 100)) },
            valueFormatter = { String.format(Locale.US, "%.0f", it) }
        )
    }

}

@Composable
fun ProfileImportExportScreen(
    lensId: String,
    profileIndex: Int,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val repo = remember(context) { SettingsRepository(context) }
    val scope = rememberCoroutineScope()
    val profileId = "${lensId}_profile_$profileIndex"
    val defaultProfileName = "Profile $profileIndex"
    val profileName by repo.getProfileNameFlow(profileId, defaultProfileName)
        .collectAsStateWithLifecycle(initialValue = defaultProfileName)
    val specs = remember { LibpatcherProfileResolver.allProfileSettingSpecs() }
    var pendingBnc by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BncProfileCodec.MIME_TYPE)
    ) { uri ->
        val contents = pendingBnc
        pendingBnc = null
        if (uri != null && contents != null) {
            scope.launch {
                busy = true
                runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(contents) }
                            ?: error("Unable to open destination")
                    }
                }.onSuccess {
                    Toast.makeText(context, "Profile exported as .bnc", Toast.LENGTH_SHORT).show()
                }.onFailure { error ->
                    Toast.makeText(context, "Export failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
                busy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                runCatching {
                    val raw = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                            ?: error("Unable to read selected file")
                    }
                    val targetCapabilities = withContext(Dispatchers.IO) {
                        BncProfileDeviceCapabilities.inspect(context, lensId)
                    }
                    repo.importProfileBnc(
                        raw = raw,
                        targetProfileId = profileId,
                        specs = specs,
                        targetCapabilities = targetCapabilities
                    )
                }.onSuccess { result ->
                    val fallback = if (result.frameSourceResolution.fallbackOccurred) {
                        " · ${result.frameSourceResolution.requested}→${result.frameSourceResolution.effective}"
                    } else ""
                    val migration = if (result.migrated) " · migrated schema ${result.sourceSchemaVersion}" else ""
                    Toast.makeText(
                        context,
                        "Imported ${result.profileName}: ${result.importedSettings} settings$fallback$migration",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { error ->
                    Toast.makeText(context, "Import failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
                busy = false
            }
        }
    }

    SettingsTopicScaffold("Profile export/import", onNavigateBack) {
        SettingsCard(
            "Profile export/import",
            "Portable BnCam profile transfer. Profile AWB is preserved with the profile; physical noise, black/white-level and color-matrix calibration remain owned by the target lens."
        ) {
            SettingValueRow(
                title = "Export profile",
                description = "Save this complete profile as ${BncProfileCodec.FILE_EXTENSION}. Profile AWB is included; physical noise, black/white-level and color-matrix calibration are not embedded.",
                value = if (busy) "Busy" else "Save .bnc",
                onClick = {
                    if (!busy) {
                        scope.launch {
                            busy = true
                            runCatching {
                                val sourceCapabilities = withContext(Dispatchers.IO) {
                                    BncProfileDeviceCapabilities.inspect(context, lensId)
                                }
                                repo.exportProfileBnc(
                                    profileId = profileId,
                                    sourceStableLensKey = lensId,
                                    defaultProfileName = profileName,
                                    bncamVersion = BuildConfig.VERSION_NAME,
                                    specs = specs,
                                    sourceFrameSources = sourceCapabilities.supportedFrameSources
                                )
                            }.onSuccess { result ->
                                pendingBnc = result.contents
                                exportLauncher.launch(result.suggestedFileName)
                            }.onFailure { error ->
                                Toast.makeText(context, "Export failed: ${error.message}", Toast.LENGTH_LONG).show()
                            }
                            busy = false
                        }
                    }
                }
            )
            SettingValueRow(
                title = "Import profile",
                description = "Load a .bnc into this profile slot. Older BnCam profile JSON remains accepted for backwards compatibility.",
                value = if (busy) "Busy" else "Load .bnc",
                onClick = {
                    if (!busy) {
                        importLauncher.launch(
                            arrayOf(
                                BncProfileCodec.MIME_TYPE,
                                "application/json",
                                "text/json",
                                "text/*",
                                "application/octet-stream"
                            )
                        )
                    }
                }
            )
        }
    }
}

@Composable
internal fun ProfileSignedSlider(
    repo: SettingsRepository,
    profileId: String,
    key: String,
    title: String,
    description: String,
    enabled: Boolean = true,
    defaultValue: Float = 0f,
    formatter: (Float) -> String = { value -> String.format(Locale.US, "%+.2f", value) }
) {
    val overridden by repo.isProfileOverrideFlow(profileId, key)
        .collectAsStateWithLifecycle(initialValue = false)
    val stored by repo.getProfileFloat(profileId, key, defaultValue)
        .collectAsStateWithLifecycle(initialValue = defaultValue)
    val binding = rememberOptimisticPersistedBinding(
        stableKey = "$profileId:$key",
        authoritativeValue = if (overridden) stored.coerceIn(-1f, 1f) else defaultValue.coerceIn(-1f, 1f),
        persist = { repo.setProfileFloatOverride(profileId, key, it.coerceIn(-1f, 1f)) }
    )
    SettingSliderRow(
        title = title,
        description = description,
        value = binding.value,
        valueRange = -1f..1f,
        enabled = enabled,
        onValueChange = binding.update,
        valueFormatter = formatter
    )
}

@Composable
private fun ProfileRangeSlider(
    repo: SettingsRepository,
    profileId: String,
    key: String,
    title: String,
    description: String,
    defaultValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean = true,
    formatter: (Float) -> String = { value -> String.format(Locale.US, "%.2f", value) }
) {
    val overridden by repo.isProfileOverrideFlow(profileId, key)
        .collectAsStateWithLifecycle(initialValue = false)
    val stored by repo.getProfileFloat(profileId, key, defaultValue)
        .collectAsStateWithLifecycle(initialValue = defaultValue)
    val binding = rememberOptimisticPersistedBinding(
        stableKey = "$profileId:$key",
        authoritativeValue = if (overridden) stored.coerceIn(valueRange) else defaultValue.coerceIn(valueRange),
        persist = { repo.setProfileFloatOverride(profileId, key, it.coerceIn(valueRange)) }
    )
    SettingSliderRow(
        title = title,
        description = description,
        value = binding.value,
        valueRange = valueRange,
        enabled = enabled,
        onValueChange = binding.update,
        valueFormatter = formatter
    )
}
