package com.plexora.app.ui

import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

// Material's own, in the accent colour. (Buttons are black or white, so its main colour isn't the accent.)

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?) = androidx.compose.material3.Switch(
    checked, onCheckedChange,
    colors = SwitchDefaults.colors(checkedTrackColor = Colors.accent, checkedThumbColor = Colors.onAccent, checkedBorderColor = Colors.accent),
)

@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?) = androidx.compose.material3.Checkbox(
    checked, onCheckedChange, colors = CheckboxDefaults.colors(checkedColor = Colors.accent, checkmarkColor = Colors.onAccent),
)

@Composable
fun Slider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null,
) = androidx.compose.material3.Slider(
    value, onValueChange, modifier, enabled, valueRange, steps, onValueChangeFinished,
    colors = SliderDefaults.colors(thumbColor = Colors.accentText, activeTrackColor = Colors.accent, inactiveTrackColor = Colors.active),
)
