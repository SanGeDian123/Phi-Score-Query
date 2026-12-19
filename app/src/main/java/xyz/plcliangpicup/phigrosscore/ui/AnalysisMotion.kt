package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal fun AnalysisReveal(order: Int = 0, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    ListEntryMotion(order, modifier, content)
}
