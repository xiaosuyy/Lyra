package com.lladlam.melox.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.lladlam.melox.R
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun MeloXGlassSlider(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    valueLabel: (Float) -> String = { "%.0f".format(it) },
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MeloXTypography.subheadline.inheritAmbientFamily())
            Text(valueLabel(value), style = MeloXTypography.subheadline.inheritAmbientFamily(), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f))
        }
        MeloXLiquidSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            stepSize = if (steps > 0) (valueRange.endInclusive - valueRange.start) / (steps + 1) else 0f,
            visibilityThreshold = 0.001f,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$title，${valueLabel(value)}" },
        )
    }
}

@Composable
fun MeloXGlassStepper(
    title: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    range: IntRange,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MeloXTypography.body.inheritAmbientFamily())
        Text(value.toString(), modifier = Modifier.width(38.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f))
        MeloXGlassIconButton(
            symbol = MeloXSymbol.Xmark,
            enabled = value > range.first,
            contentDescription = stringResource(R.string.a11y_decrease_value, title),
            onClick = { onValueChange((value - 1).coerceIn(range)) },
        )
        Spacer(Modifier.width(6.dp))
        MeloXGlassIconButton(
            symbol = MeloXSymbol.Plus,
            enabled = value < range.last,
            contentDescription = stringResource(R.string.a11y_increase_value, title),
            onClick = { onValueChange((value + 1).coerceIn(range)) },
        )
    }
}

@Composable
fun MeloXBottomSearchToolbar(
    value: String,
    onValueChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .meloXGlassSurface(MeloXShapes.capsule, material = MeloXGlassMaterial.Regular)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeloXSymbolIcon(MeloXSymbol.Search, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .56f))
        MeloXGlassTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text(placeholder ?: stringResource(R.string.search_content_description), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f)) },
        )
        MeloXGlassIconButton(MeloXSymbol.Xmark, onClose, contentDescription = stringResource(R.string.a11y_close_search))
    }
}

@Composable
fun MeloXGlassAlert(
    visible: Boolean,
    title: String,
    message: String,
    confirmTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    fieldValue: String? = null,
    onFieldValueChange: ((String) -> Unit)? = null,
) {
    MeloXGlassDialog(visible = visible, onDismiss = onDismiss) {
        Text(title, style = MeloXTypography.title2.inheritAmbientFamily(), fontWeight = FontWeight.Bold)
        Text(message, modifier = Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f))
        if (fieldValue != null && onFieldValueChange != null) {
            MeloXGlassTextField(fieldValue, onFieldValueChange, Modifier.fillMaxWidth().padding(top = 14.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MeloXGlassButton(onDismiss, Modifier.weight(1f), contentPadding = PaddingValues(vertical = 11.dp)) { Text(stringResource(R.string.action_cancel)) }
            MeloXGlassButton(onConfirm, Modifier.weight(1f), style = MeloXGlassButtonStyle.BorderedProminent, contentPadding = PaddingValues(vertical = 11.dp)) { Text(confirmTitle) }
        }
    }
}

@Composable
fun MeloXGlassModalSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .meloXGlassSurface(MeloXShapes.sheet, material = MeloXGlassMaterial.Regular)
            .padding(18.dp),
        content = content,
    )
}

@Composable
fun MeloXGlassColorPicker(
    colors: List<Color>,
    selectedColor: Color,
    onColorSelected: (Color) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        colors.forEachIndexed { index, color ->
            val selected = color == selectedColor
            val colorLabel = androidx.compose.ui.res.stringResource(
                com.lladlam.melox.R.string.glass_color_option,
                index + 1,
            )
            Box(
                Modifier
                    .size(44.dp)
                    .semantics {
                        role = Role.RadioButton
                        this.selected = selected
                        contentDescription = colorLabel
                    }
                    .clickable(role = Role.RadioButton) { onColorSelected(color) }
                    .padding(if (selected) 3.dp else 5.dp)
                    .background(color, CircleShape),
            )
        }
    }
}
