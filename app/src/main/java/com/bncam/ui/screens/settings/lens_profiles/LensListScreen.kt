package com.bncam.ui.screens.settings.lens_profiles

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bncam.core.engine.LensInfo
import com.bncam.data.settings.SettingsRepository
import com.bncam.ui.components.AccentPistachio
import com.bncam.ui.components.SettingLabel
import com.bncam.ui.components.SettingValueRow
import com.bncam.ui.components.SettingsRowShape
import com.bncam.ui.components.settingsRow
import com.bncam.ui.screens.settings.SettingsCard
import com.bncam.ui.screens.settings.SettingsDialog
import com.bncam.ui.screens.settings.SettingsTopicScaffold
import com.bncam.ui.screens.settings.settingsFieldColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LensListScreen(
    allLenses: List<LensInfo>,
    visibleLensIds: Set<String>, // Deze laten we staan voor backwards compatibility in de parameters
    onToggleVisibility: (String, Boolean) -> Unit, // Idem
    onInjectVendorTag: (String, String, String, String) -> Unit, // Idem
    onNavigateToVendorTags: () -> Unit, // NIEUW: Link naar de beheerpagina
    onNavigateToLensDetail: (String) -> Unit,
    onDiscoverManualLenses: suspend () -> List<LensInfo>,
    onResolveManualLensId: suspend (String) -> LensInfo?,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val settingsRepo = remember { SettingsRepository(context) }
    val coroutineScope = rememberCoroutineScope()

    // --- DIALOOG STATES ---
    var showLensPickerForSlot by remember { mutableStateOf<String?>(null) }
    var showNamingForSlot by remember { mutableStateOf<String?>(null) }
    var discoveredManualLenses by remember { mutableStateOf<List<LensInfo>>(emptyList()) }
    var manualLensIdInput by remember { mutableStateOf("") }
    var manualLensValidation by remember { mutableStateOf<String?>(null) }
    var manualDiscoveryRunning by remember { mutableStateOf(false) }
    var manualResolveRunning by remember { mutableStateOf(false) }

    val pickerLenses = remember(allLenses, discoveredManualLenses) {
        (allLenses + discoveredManualLenses)
            .distinctBy { it.id }
            .sortedWith(
                compareBy<LensInfo> { it.id.toIntOrNull() ?: Int.MAX_VALUE }
                    .thenBy { it.id }
            )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        SettingsTopicScaffold("Lens Configuration", onNavigateBack) {
            // KAART 1: PRIMARY LENSES
            SlotCardSection(
                title = "Primary Lenses",
                description = "The most important cameras. Link the physical lenses to the viewfinder here.",
                slots = SettingsRepository.PRIMARY_SLOTS,
                settingsRepo = settingsRepo,
                allLenses = allLenses,
                onOpenPicker = { showLensPickerForSlot = it },
                onOpenNaming = { showNamingForSlot = it },
                onRowClick = { lensId -> onNavigateToLensDetail(lensId) }
            )

            // KAART 2: EXTRA LENSES
            SlotCardSection(
                title = "Extra Slots",
                description = "Optional extra slots for specific sensor routes or hidden cameras.",
                slots = SettingsRepository.EXTRA_SLOTS,
                settingsRepo = settingsRepo,
                allLenses = allLenses,
                onOpenPicker = { showLensPickerForSlot = it },
                onOpenNaming = { showNamingForSlot = it },
                onRowClick = { lensId -> onNavigateToLensDetail(lensId) }
            )

            SettingsCard("Vendor Tags & OpModes", "Manage hardware injections and custom OpModes for your assigned lenses.") {
                SettingValueRow("Configured Vendor Tags", "See and configure the list of all assigned Vendor Tags.", "Configure", onClick = onNavigateToVendorTags)
            }
        }

        // ==========================================
        // DIALOOG 1: LENS ID PICKER
        // ==========================================
        if (showLensPickerForSlot != null) {
            val slotName = showLensPickerForSlot!!
            SettingsDialog(
                onDismissRequest = { showLensPickerForSlot = null },
                title = { Text("Assign Lens to $slotName") },
                text = {
                    Column(Modifier.fillMaxWidth()) {
                        // Optie om leeg te maken
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    coroutineScope.launch { settingsRepo.setSlotLensId(slotName, null) }
                                    showLensPickerForSlot = null
                                }
                                .heightIn(min = 48.dp).padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "None (Unassigned)", color = Color(0xFFFF6B6B), fontSize = 16.sp)
                        }
                        HorizontalDivider(color = Color.DarkGray)

                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Manual Lens ID",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Enter any Camera2 Lens ID. BnCam validates it against the HAL before assigning it.",
                            color = Color.Gray,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            shape = SettingsRowShape,
                            value = manualLensIdInput,
                            onValueChange = {
                                manualLensIdInput = it
                                manualLensValidation = null
                            },
                            label = { Text("Lens ID") },
                            singleLine = true,
                            enabled = !manualResolveRunning,
                            modifier = Modifier.fillMaxWidth(),
                            colors = settingsFieldColors()
                        )
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            TextButton(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = manualLensIdInput.isNotBlank() && !manualResolveRunning,
                                onClick = {
                                    val requestedId = manualLensIdInput.trim()
                                    coroutineScope.launch {
                                        manualResolveRunning = true
                                        manualLensValidation = null
                                        val resolved = runCatching { onResolveManualLensId(requestedId) }.getOrNull()
                                        manualResolveRunning = false
                                        if (resolved != null) {
                                            settingsRepo.setSlotLensId(slotName, resolved.id)
                                            discoveredManualLenses = (discoveredManualLenses + resolved).distinctBy { it.id }
                                            manualLensIdInput = ""
                                            showLensPickerForSlot = null
                                        } else {
                                            manualLensValidation = "Lens ID '$requestedId' is not exposed by Camera2 on this device."
                                        }
                                    }
                                }
                            ) {
                                Text(if (manualResolveRunning) "Validating..." else "Validate & assign", color = AccentPistachio)
                            }
                            TextButton(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !manualDiscoveryRunning,
                                onClick = {
                                    coroutineScope.launch {
                                        manualDiscoveryRunning = true
                                        manualLensValidation = null
                                        val discovered = runCatching { onDiscoverManualLenses() }.getOrElse { emptyList() }
                                        manualDiscoveryRunning = false
                                        discoveredManualLenses = discovered
                                        manualLensValidation = if (discovered.isEmpty()) {
                                            "No additional hidden Lens IDs were exposed by Camera2."
                                        } else {
                                            "Found ${discovered.size} Camera2 Lens ID(s)."
                                        }
                                    }
                                }
                            ) {
                                Text(if (manualDiscoveryRunning) "Scanning..." else "Scan hidden IDs", color = Color.White)
                            }
                        }
                        if (manualDiscoveryRunning || manualResolveRunning) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                color = AccentPistachio,
                                trackColor = Color.DarkGray
                            )
                        }
                        manualLensValidation?.let { message ->
                            Text(
                                text = message,
                                color = Color.Gray,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }

                        HorizontalDivider(color = Color.DarkGray)
                        Spacer(modifier = Modifier.height(4.dp))

                        // Camera2-exposed, physical, probed and manually discovered lenses.
                        pickerLenses.forEach { lens ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        coroutineScope.launch { settingsRepo.setSlotLensId(slotName, lens.id) }
                                        showLensPickerForSlot = null
                                    }
                                    .heightIn(min = 48.dp).padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(text = lens.listTitle, color = Color.White, fontSize = 16.sp)
                                    Text(text = lens.listDescription, color = Color.Gray, fontSize = 12.sp)
                                }
                                Text(text = "ID: ${lens.id}", color = AccentPistachio, fontSize = 14.sp)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showLensPickerForSlot = null }) {
                        Text("Cancel", color = Color.Gray)
                    }
                }
            )
        }

        // ==========================================
        // DIALOOG 2: CUSTOM NAMING
        // ==========================================
        if (showNamingForSlot != null) {
            val slotName = showNamingForSlot!!
            // Haal de huidige custom naam op (of de default)
            val currentCustomName by settingsRepo.getSlotCustomNameFlow(slotName).collectAsState(initial = slotName)
            var inputName by remember { mutableStateOf(currentCustomName) }

            SettingsDialog(
                onDismissRequest = { showNamingForSlot = null },
                title = { Text("Rename $slotName") },
                text = {
                    OutlinedTextField(
                        shape = SettingsRowShape,
                        value = inputName,
                        onValueChange = { inputName = it },
                        label = { Text("Display Name", color = Color.Gray) },
                        singleLine = true,
                        colors = settingsFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (inputName.isNotBlank()) {
                            coroutineScope.launch { settingsRepo.setSlotCustomName(slotName, inputName.trim()) }
                            showNamingForSlot = null
                        }
                    }) {
                        Text("Save", color = AccentPistachio, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showNamingForSlot = null }) {
                        Text("Cancel", color = Color.Gray)
                    }
                }
            )
        }
    }
}

// ==========================================
// HERBRUIKBARE COMPONENT: SLOT CARD
// ==========================================
@Composable
fun SlotCardSection(
    title: String,
    description: String,
    slots: List<String>,
    settingsRepo: SettingsRepository,
    allLenses: List<LensInfo>,
    onOpenPicker: (String) -> Unit,
    onOpenNaming: (String) -> Unit,
    onRowClick: (String) -> Unit
) {
    SettingsCard(title, description) {
        slots.forEach { slotName ->
            val assignedLensId by settingsRepo.getSlotLensIdFlow(slotName).collectAsState(initial = null)
            val customName by settingsRepo.getSlotCustomNameFlow(slotName).collectAsState(initial = slotName)

            val assignedLens = allLenses.find { it.id == assignedLensId }

            val openLens = assignedLensId?.let { id -> Modifier.clickable { onRowClick(id) } } ?: Modifier
            Column(Modifier.settingsRow(openLens)) {
                SettingLabel(customName, assignedLens?.listTitle ?: "Unassigned", enabled = assignedLensId != null)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onOpenPicker(slotName) }, modifier = Modifier.weight(1f)) {
                        Text("Lens ID", color = Color.White)
                    }
                    TextButton(onClick = { onOpenNaming(slotName) }, modifier = Modifier.weight(1f)) {
                        Text("Naming", color = Color.White)
                    }
                }
            }
        }
    }
}
