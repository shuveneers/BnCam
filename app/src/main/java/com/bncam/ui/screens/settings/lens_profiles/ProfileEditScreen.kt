package com.bncam.ui.screens.settings.lens_profiles

import com.bncam.core.engine.rawSizes
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.graphics.ImageFormat
import android.content.Context
import android.util.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bncam.core.engine.CaptureStrategy
import com.bncam.data.settings.SettingsRepository
import com.bncam.core.capture.FrameCapacityPolicy
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.screens.settings.SettingsCard
import java.util.Locale
import com.bncam.ui.components.AccentPistachio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


@Composable
fun ProfileEditScreen(
    lensId: String,
    profileIndex: Int,
    initialName: String,
    initialMode: CaptureStrategy,
    onSaveName: (String) -> Unit,
    onSaveMode: (CaptureStrategy) -> Unit,
    onNavigateToPhoto: (com.bncam.core.quality.PhotoPage) -> Unit = {},
    onNavigateToOriginalSettings: () -> Unit = {},
    onNavigateToProfileTransfer: () -> Unit = {},
    onNavigateBack: () -> Unit
) {
    val profileId = "${lensId}_profile_$profileIndex"

    val context = LocalContext.current
    val repo = remember(context) { SettingsRepository(context) }
    val scope = rememberCoroutineScope()
    val frameSourceSupport by produceState<FrameSourceSupport?>(null, context, lensId) {
        value = withContext(Dispatchers.IO) { scanFrameSourceSupport(context, lensId) }
    }

    val captureMode by repo.getProfileCaptureModeFlow(profileId).collectAsStateWithLifecycle(initialValue = initialMode)
    val profileName by repo.getProfileNameFlow(profileId, initialName).collectAsStateWithLifecycle(initialValue = initialName)
    val persistedPreferredFrame by repo.getProfileFrameSourceFlow(profileId).collectAsStateWithLifecycle(initialValue = "YUV")
    var preferredFrameUi by remember(profileId) { mutableStateOf("YUV") }
    var pendingPreferredFrameUi by remember(profileId) { mutableStateOf<String?>(null) }
    val overviewScrollState = rememberScrollState()

    val activeFrameSource = preferredFrameUi
    val resolvedFrameSourceSupport = frameSourceSupport ?: FrameSourceSupport(
        yuvSupported = false,
        raw10Supported = false,
        rawSensorSupported = false,
        rawCapability = false,
        yuvBestSize = null,
        raw10BestSize = null,
        rawSensorBestSize = null
    )
    LaunchedEffect(profileId, persistedPreferredFrame) {
        val pending = pendingPreferredFrameUi
        if (pending == null || persistedPreferredFrame == pending) {
            preferredFrameUi = persistedPreferredFrame
            if (persistedPreferredFrame == pending) pendingPreferredFrameUi = null
        }
    }

    var showNameDialog by remember { mutableStateOf(false) }
    var showModeDialog by remember { mutableStateOf(false) }
    var showFrameSourceDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black)
                    .systemBarsPadding()
                    .padding(vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(16.dp)
                        .size(32.dp)
                        .clickable {
                            onNavigateBack()
                        }
                )
                Text(
                    text = "Profile Settings",
                    color = Color.White,
                    fontWeight = FontWeight.Light,
                    fontSize = 38.sp,
                    letterSpacing = (-1).sp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }
        },
        containerColor = Color.Black
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(overviewScrollState)
                .padding(bottom = 32.dp)
        ) {
            SettingsCard(title = profileName, description = "Linked to lens ID: $lensId") {
                SettingValueRow(
                    title = "Profile title",
                    description = "Rename for the UI.",
                    value = "Edit",
                    onClick = { showNameDialog = true }
                )
                SettingValueRow(
                    title = "Capture mode",
                    description = "Select core shooting behavior.",
                    value = captureMode.label,
                    onClick = { showModeDialog = true }
                )
                SettingValueRow(
                    title = "Buffer Type / Pipeline",
                    description = resolvedFrameSourceSupport.summaryForUi(),
                    value = activeFrameSource,
                    onClick = { showFrameSourceDialog = true }
                )

                SettingValueRow(
                    title = "Original settings",
                    description = "Capture, image processing and JPEG output.",
                    value = "Open",
                    onClick = onNavigateToOriginalSettings
                )
                com.bncam.core.quality.PhotoPage.entries.forEach { page ->
                    SettingValueRow(
                        title = page.title, description = page.hint, value = "Open",
                        onClick = { onNavigateToPhoto(page) }
                    )
                }
                SettingValueRow(
                    title = "Profile export/import",
                    description = "Save or load a .bnc profile.",
                    value = "Open",
                    onClick = onNavigateToProfileTransfer
                )
            }
        }
    }

    if (showNameDialog) {
        var tempName by remember { mutableStateOf(profileName) }
        AlertDialog(
            onDismissRequest = { showNameDialog = false },
            containerColor = Color(0xFF222222),
            title = { Text("Edit Profile Title", color = Color.White) },
            text = {
                OutlinedTextField(
                    value = tempName,
                    onValueChange = { tempName = it },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = AccentPistachio,
                        unfocusedBorderColor = Color(0xFF555555)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (tempName.isNotBlank()) {
                        onSaveName(tempName)
                    }
                    showNameDialog = false
                }) {
                    Text("Save", color = AccentPistachio, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNameDialog = false }) {
                    Text("Cancel", color = Color.Gray)
                }
            }
        )
    }

    if (showModeDialog) {
        AlertDialog(
            onDismissRequest = { showModeDialog = false },
            containerColor = Color(0xFF1E1E1E),
            title = { Text("Capture Mode", color = Color.White) },
            text = {
                Column {
                    CaptureStrategy.entries
                        .filter { it != CaptureStrategy.HDR_ENHANCED }
                        .forEach { strategy ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSaveMode(strategy)
                                    showModeDialog = false
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = (captureMode == strategy),
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = AccentPistachio)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(strategy.label, color = Color.White, fontSize = 16.sp)
                                Text(strategy.description, color = Color.Gray, fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModeDialog = false }) { Text("Cancel", color = Color.Gray) }
            }
        )
    }

    if (showFrameSourceDialog) {
        val options = resolvedFrameSourceSupport.options()
        AlertDialog(
            onDismissRequest = { showFrameSourceDialog = false },
            containerColor = Color(0xFF1E1E1E),
            title = { Text("Buffer Type / Pipeline", color = Color.White) },
            text = {
                Column {
                    Text(
                        text = "Only formats advertised by this active sensor are selectable. Unsupported RAW modes are locked instead of falling back to YUV.",
                        color = Color.Gray,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                    )
                    options.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = option.supported) {
                                    preferredFrameUi = option.key
                                    pendingPreferredFrameUi = option.key
                                    scope.launch { repo.setProfileFrameSource(profileId, option.key) }
                                    showFrameSourceDialog = false
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = (activeFrameSource == option.key),
                                onClick = null,
                                enabled = option.supported,
                                colors = RadioButtonDefaults.colors(selectedColor = AccentPistachio)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    option.key,
                                    color = if (option.supported) Color.White else Color.Gray,
                                    fontSize = 16.sp
                                )
                                Text(
                                    option.description,
                                    color = if (option.supported) Color.Gray else Color(0xFF777777),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFrameSourceDialog = false }) { Text("Cancel", color = Color.Gray) }
            }
        )
    }
}

private data class FrameSourceUiOption(
    val key: String,
    val description: String,
    val supported: Boolean
)

private data class FrameSourceSupport(
    val yuvSupported: Boolean,
    val raw10Supported: Boolean,
    val rawSensorSupported: Boolean,
    val rawCapability: Boolean,
    val yuvBestSize: Size?,
    val raw10BestSize: Size?,
    val rawSensorBestSize: Size?
) {
    fun isSupported(source: String): Boolean {
        return when (source.uppercase(Locale.US)) {
            "RAW_SENSOR" -> rawSensorSupported
            "RAW10" -> raw10Supported
            else -> yuvSupported
        }
    }

    fun summaryForUi(): String {
        val available = mutableListOf<String>()
        if (yuvSupported) available += "YUV"
        if (raw10Supported) available += "RAW10"
        if (rawSensorSupported) available += "RAW_SENSOR"
        val availableText = if (available.isEmpty()) "none" else available.joinToString()
        return "Available on this sensor: $availableText. Unsupported RAW modes are locked; no YUV fallback."
    }

    fun options(): List<FrameSourceUiOption> {
        return listOf(
            FrameSourceUiOption(
                key = "YUV",
                description = if (yuvSupported) {
                    "YUV_420_888, warm-buffer target ${FrameCapacityPolicy.YUV_WARM_BUFFER_TARGET} frames, processing max ${FrameCapacityPolicy.YUV_PROCESSING_MAXIMUM}${sizeSuffix(yuvBestSize)}"
                } else {
                    "Unavailable: this sensor does not advertise YUV_420_888 output."
                },
                supported = yuvSupported
            ),
            FrameSourceUiOption(
                key = "RAW10",
                description = if (raw10Supported) {
                    "10-bit packed Bayer, warm-buffer target ${FrameCapacityPolicy.RAW10_WARM_BUFFER_TARGET} frames, processing max ${FrameCapacityPolicy.RAW10_PROCESSING_MAXIMUM}${sizeSuffix(raw10BestSize)}"
                } else if (!rawCapability) {
                    "Unavailable: this sensor does not advertise Android RAW capability."
                } else {
                    "Unavailable: this sensor does not advertise RAW10 output sizes."
                },
                supported = raw10Supported
            ),
            FrameSourceUiOption(
                key = "RAW_SENSOR",
                description = if (rawSensorSupported) {
                    "16-bit RAW sensor, warm-buffer target ${FrameCapacityPolicy.RAW_SENSOR_WARM_BUFFER_TARGET} frames, processing max ${FrameCapacityPolicy.RAW_SENSOR_PROCESSING_MAXIMUM}${sizeSuffix(rawSensorBestSize)}"
                } else if (!rawCapability) {
                    "Unavailable: this sensor does not advertise Android RAW capability."
                } else {
                    "Unavailable: this sensor has RAW capability but no RAW_SENSOR output size."
                },
                supported = rawSensorSupported
            )
        )
    }
}

private fun sizeSuffix(size: Size?): String {
    return size?.let { " (${it.width} x ${it.height})" } ?: ""
}

private fun scanFrameSourceSupport(context: Context, lensId: String): FrameSourceSupport {
    return try {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val chars = manager.getCameraCharacteristics(lensId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val rawCapability = capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)

        val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        val raw10Sizes = map.rawSizes(ImageFormat.RAW10).toTypedArray()
        val rawSensorSizes = map.rawSizes(ImageFormat.RAW_SENSOR).toTypedArray()

        FrameSourceSupport(
            yuvSupported = yuvSizes.isNotEmpty(),
            raw10Supported = rawCapability && raw10Sizes.isNotEmpty(),
            rawSensorSupported = rawCapability && rawSensorSizes.isNotEmpty(),
            rawCapability = rawCapability,
            yuvBestSize = yuvSizes.maxByOrNull { it.width * it.height },
            raw10BestSize = raw10Sizes.maxByOrNull { it.width * it.height },
            rawSensorBestSize = rawSensorSizes.maxByOrNull { it.width * it.height }
        )
    } catch (t: Throwable) {
        FrameSourceSupport(
            yuvSupported = false,
            raw10Supported = false,
            rawSensorSupported = false,
            rawCapability = false,
            yuvBestSize = null,
            raw10BestSize = null,
            rawSensorBestSize = null
        )
    }
}
