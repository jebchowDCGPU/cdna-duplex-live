package com.example.omnilive.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.omnilive.ui.theme.InkSoft
import com.example.omnilive.ui.theme.Mint
import com.example.omnilive.ui.theme.Panel
import com.example.omnilive.ui.theme.Sakura
import com.example.omnilive.ui.theme.TextSecondary

@Composable
fun HeroBackground(content: @Composable () -> Unit) {
    Column(Modifier.background(Brush.verticalGradient(listOf(InkSoft, MaterialTheme.colorScheme.background)))) { content() }
}

@Composable
fun PanelCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = Panel.copy(alpha = .92f), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .6f))) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun SettingsGroup(title: String, detail: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    PanelCard {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if (expanded) "Collapse $title" else "Expand $title", tint = Sakura)
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun SectionHeading(eyebrow: String, title: String, subtitle: String? = null) {
    Column {
        Text(eyebrow, style = MaterialTheme.typography.labelLarge, letterSpacing = 3.sp, color = Sakura)
        Spacer(Modifier.height(5.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        if (subtitle != null) { Spacer(Modifier.height(7.dp)); Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary) }
    }
}

@Composable
fun CallAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true, destructive: Boolean = false) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalIconButton(
            onClick = onClick, modifier = Modifier.size(64.dp), enabled = enabled,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = if (destructive) MaterialTheme.colorScheme.error else if (selected) Mint else Panel,
                contentColor = if (destructive || selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                disabledContainerColor = Panel.copy(alpha = .35f), disabledContentColor = TextSecondary.copy(alpha = .35f),
            ),
        ) { Icon(icon, contentDescription = label, modifier = Modifier.size(26.dp)) }
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (enabled) TextSecondary else TextSecondary.copy(alpha = .4f))
    }
}

@Composable
fun StatusPill(text: String, color: Color = Mint) {
    Surface(shape = CircleShape, color = color.copy(alpha = .11f), border = BorderStroke(1.dp, color.copy(alpha = .28f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            CanvasDot(color)
            Spacer(Modifier.size(7.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

@Composable
private fun CanvasDot(color: Color) {
    Surface(Modifier.size(7.dp), shape = CircleShape, color = color) {}
}
