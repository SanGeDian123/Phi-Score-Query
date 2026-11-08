package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

@Composable internal fun AnalysisReveal(order: Int = 0, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, appTween(260, delayMillis = (order * 35).coerceAtMost(140))) }
    Box(modifier.graphicsLayer {
        alpha = progress.value
        translationY = 14.dp.toPx() * (1f - progress.value)
    }) { content() }
}
