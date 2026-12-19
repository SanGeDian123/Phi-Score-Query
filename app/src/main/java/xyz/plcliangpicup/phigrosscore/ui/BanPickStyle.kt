package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal val BpPanelColor @Composable get() = AppSurface
internal val BpSheetColor @Composable get() = AppSurface
internal val BpText @Composable get() = MaterialTheme.colorScheme.onSurface
internal val BpMuted @Composable get() = AppTextMuted
internal val BpLine @Composable get() = MaterialTheme.colorScheme.outlineVariant
internal val BpCyan @Composable get() = AppAccent
internal val BpRed @Composable get() = AppDanger
internal val BpGreen @Composable get() = if (AppSurface.luminance() < .5f) Color(0xFF76E7C7) else Color(0xFF087857)
internal val BpYellow @Composable get() = if (AppSurface.luminance() < .5f) Color(0xFFFFCC80) else Color(0xFF915300)
internal val BpShape @Composable get() = MaterialTheme.shapes.medium

@Composable
internal fun BpLevelFilter(level: String, selected: Boolean, enabled: Boolean = true, click: () -> Unit) {
    val ink = difficultyInk(level)
    FilterChip(
        selected = selected, enabled = enabled, onClick = click,
        label = { Text(level, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal) },
        colors = FilterChipDefaults.filterChipColors(
            labelColor = ink, selectedLabelColor = ink, selectedContainerColor = ink.copy(alpha = .12f),
        ),
        border = BorderStroke(1.dp, if (selected) ink.copy(alpha = .65f) else BpLine),
    )
}

@Composable
internal fun BpLevelText(levels: List<String>, prefix: String = "", suffix: String = "") {
    val colors = levels.map { difficultyInk(it) }
    Text(buildAnnotatedString {
        append(prefix)
        levels.forEachIndexed { index, level ->
            if (index > 0) append(" / ")
            withStyle(SpanStyle(color = colors[index], fontWeight = FontWeight.SemiBold)) { append(level) }
        }
        append(suffix)
    })
}

@Composable
internal fun BpScene(songSearch: BpSongSearch? = null, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides BpText, LocalBpSongSearch provides songSearch) {
        Box(Modifier.fillMaxSize().background(AppBackground)) { content() }
    }
}

@Composable
internal fun BpPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = BpShape, color = AppSurface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun BpPrimary(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Button(onClick = onClick, enabled = enabled, interactionSource = press,
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).appPressMotion(press),
        shape = MaterialTheme.shapes.small) { Text(text, fontWeight = FontWeight.SemiBold) }
}
