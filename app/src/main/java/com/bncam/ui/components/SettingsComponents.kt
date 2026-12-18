package com.bncam.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

// De vaste accentkleur voor de componenten in dit bestand
val AccentPistachio = Color(0xFFB2D3A8)

internal val SettingsRowShape = RoundedCornerShape(12.dp)

internal fun Modifier.settingsRow(interaction: Modifier = Modifier, enabled: Boolean = true) =
    fillMaxWidth().padding(vertical = 6.dp).clip(SettingsRowShape)
        .background(Color.DarkGray.copy(alpha = if (enabled) 0.3f else 0.15f))
        .then(interaction).padding(horizontal = 20.dp, vertical = 16.dp)

@Composable
internal fun SettingLabel(title: String, description: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Column(modifier) {
        Text(title, color = if (enabled) Color.White else Color.Gray, fontSize = 16.sp,
            lineHeight = 20.sp, fontWeight = FontWeight.Medium)
        if (description.isNotBlank()) {
            Text(description, color = Color.Gray, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
internal fun SettingsSwitch(checked: Boolean, enabled: Boolean = true, onCheckedChange: ((Boolean) -> Unit)?) {
    Switch(
        checked = checked, enabled = enabled, onCheckedChange = onCheckedChange,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = Color.Gray,
            uncheckedThumbColor = Color.DarkGray, uncheckedTrackColor = Color.Black
        )
    )
}

@Composable
fun SettingToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val interaction = Modifier.toggleable(
        value = checked, role = Role.Switch, onValueChange = onCheckedChange,
        interactionSource = remember { MutableInteractionSource() }, indication = null
    )
    BoxWithConstraints(Modifier.settingsRow(interaction)) {
        if (maxWidth < 155.dp * LocalDensity.current.fontScale) {
            Column {
                SettingLabel(title, description)
                Box(Modifier.align(Alignment.End)) { SettingsSwitch(checked, onCheckedChange = null) }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingLabel(title, description, Modifier.weight(1f).padding(end = 16.dp))
                SettingsSwitch(checked, onCheckedChange = null)
            }
        }
    }
}

@Composable
internal fun SettingsInfoRow(label: String, value: String) {
    SettingPair(value, Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = Color.Gray, fontSize = 14.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun SettingPair(
    value: String,
    modifier: Modifier,
    enabled: Boolean = true,
    longDescription: Boolean = false,
    label: @Composable () -> Unit
) {
    BoxWithConstraints(modifier) {
        val scale = LocalDensity.current.fontScale
        // Avoid squeezing a paragraph into half a row beside a long technical value.
        val stacked = maxWidth < 190.dp * scale ||
            (value.length > 12 && (longDescription || maxWidth < 246.dp * scale))
        val valueText: @Composable (Modifier) -> Unit = {
            Text(value, modifier = it, color = if (enabled) Color.White else Color.Gray,
                fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, lineHeight = 18.sp)
        }
        if (stacked) {
            Column {
                label()
                valueText(Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        } else {
            val limit = minOf(156.dp, maxWidth * 0.52f)
            Row {
                Box(Modifier.weight(1f).padding(end = 12.dp)) { label() }
                valueText(Modifier.widthIn(max = limit))
            }
        }
    }
}

@Composable
fun SettingValueRow(
    title: String,
    description: String,
    value: String,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val interaction = if (onClick == null) Modifier else Modifier.clickable(
        enabled = enabled, role = Role.Button, onClick = onClick,
        interactionSource = remember { MutableInteractionSource() }, indication = null
    )
    SettingPair(value, Modifier.settingsRow(interaction), enabled, longDescription = description.length > 90) {
        SettingLabel(title, description, enabled = enabled)
    }
}

@Composable
fun SettingSliderRow(
    title: String,
    description: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, // Standaard range 0.00 tot 1.00
    enabled: Boolean = true,
    onValueChange: (Float) -> Unit,
    // Formatteert het getal standaard naar 2 decimalen, bijv. "0.47"
    valueFormatter: (Float) -> String = { String.format(Locale.US, "%.2f", it) },
    onValueChangeFinished: (() -> Unit)? = null,
    onResetValue: (() -> Unit)? = null
) {
    Column(Modifier.settingsRow(enabled = enabled)) {
        SettingLabel(title, description, enabled = enabled)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onResetValue != null) {
                TextButton(onClick = onResetValue, modifier = Modifier.semantics { contentDescription = "Reset $title" }) {
                    Text("Reset", color = AccentPistachio, fontSize = 12.sp)
                }
            }
            Text(valueFormatter(value), Modifier.weight(1f), textAlign = TextAlign.End,
                color = if (enabled) AccentPistachio else Color.Gray, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }

        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = enabled,
            onValueChangeFinished = { onValueChangeFinished?.invoke() },
            colors = SliderDefaults.colors(
                thumbColor = if (enabled) Color.White else Color.Gray,
                activeTrackColor = if (enabled) AccentPistachio else Color.Gray,
                inactiveTrackColor = Color.Gray.copy(alpha = 0.3f)
            ),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title }
        )
    }
}