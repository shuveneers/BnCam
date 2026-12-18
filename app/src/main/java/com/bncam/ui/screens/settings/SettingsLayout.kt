package com.bncam.ui.screens.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bncam.ui.components.AccentPistachio
import com.bncam.ui.components.SettingLabel

private val PageMargin = 16.dp
private val CardShape = RoundedCornerShape(24.dp)
internal val SettingsDialogColor = Color(0xFF1E1E1E)

internal fun Modifier.settingsPage() = fillMaxSize().background(Color.Black)
    .safeDrawingPadding()

@Composable
internal fun SettingsPageHeader(title: String, onNavigateBack: () -> Unit, enabled: Boolean = true) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        IconButton(onClick = onNavigateBack, enabled = enabled, modifier = Modifier.size(64.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.size(32.dp), tint = Color.White)
        }
        Text(
            title, color = Color.White, fontWeight = FontWeight.Light,
            fontSize = 38.sp, lineHeight = 44.sp, letterSpacing = (-1).sp,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
        )
    }
}

@Composable
internal fun SettingsTopicScaffold(
    title: String,
    onNavigateBack: () -> Unit,
    scrollState: ScrollState = rememberScrollState(),
    backEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.settingsPage()) {
        // Keep the content reachable with the IME open, in landscape and at large font scales.
        val scrollHeader = maxHeight < 420.dp * LocalDensity.current.fontScale
        Column {
            if (!scrollHeader) SettingsPageHeader(title, onNavigateBack, backEnabled)
            Column(Modifier.fillMaxSize().verticalScroll(scrollState).padding(bottom = 32.dp)) {
                if (scrollHeader) SettingsPageHeader(title, onNavigateBack, backEnabled)
                content()
            }
        }
    }
}

@Composable
internal fun SettingsCard(
    title: String? = null,
    description: String? = null,
    interaction: Modifier = Modifier,
    content: (@Composable ColumnScope.() -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = 8.dp)
            .clip(CardShape).background(Color.DarkGray.copy(alpha = 0.3f))
            .then(interaction).padding(16.dp)
    ) {
        if (title != null) {
            Text(title, color = Color.White, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
            if (!description.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(description, color = Color.Gray, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
        if (content != null) {
            if (title != null) Spacer(Modifier.height(if (description.isNullOrBlank()) 10.dp else 16.dp))
            content()
        }
    }
}

@Composable
internal fun SettingsActionButton(
    text: String,
    standalone: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = if (standalone) PageMargin else 0.dp, vertical = if (standalone) 12.dp else 6.dp)
            .heightIn(min = 54.dp),
        shape = RoundedCornerShape(28.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (destructive) Color(0xFF8B1A1A) else Color(0xFF2C2C2C),
            contentColor = Color.White,
            disabledContainerColor = Color(0xFF1F1F1F), disabledContentColor = Color.Gray
        )
    ) {
        Text(text, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun SettingsDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismissRequest, shape = CardShape, containerColor = SettingsDialogColor,
        titleContentColor = Color.White, textContentColor = Color.LightGray,
        title = { ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold), title) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                text()
            }
        },
        confirmButton = confirmButton,
        dismissButton = dismissButton
    )
}

@Composable
internal fun settingsFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedContainerColor = Color.DarkGray.copy(alpha = 0.3f),
    unfocusedContainerColor = Color.DarkGray.copy(alpha = 0.3f),
    cursorColor = AccentPistachio, focusedBorderColor = AccentPistachio,
    unfocusedBorderColor = Color.DarkGray, focusedLabelColor = AccentPistachio,
    unfocusedLabelColor = Color.Gray, errorBorderColor = Color(0xFFFF7777)
)

@Composable
internal fun SettingsOptionGroup(title: String) {
    Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

@Composable
internal fun SettingsOption(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    description: String = "",
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        RadioButton(selected, onClick = null, enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = AccentPistachio, unselectedColor = Color.Gray))
        SettingLabel(label, description, Modifier.weight(1f).padding(start = 12.dp), enabled)
    }
}

@Composable
internal fun <T> SettingsSelectionDialog(
    title: String,
    options: List<T>,
    value: T,
    label: (T) -> String,
    onDismiss: () -> Unit,
    onSelected: (T) -> Unit
) {
    SettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { option ->
                    SettingsOption(label(option), option == value) {
                        onSelected(option)
                        onDismiss()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Color.Gray) } }
    )
}
