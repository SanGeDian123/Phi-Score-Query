package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import xyz.plcliangpicup.phigrosscore.data.TestRelease

@Composable
internal fun TestWelcomeDialog(onConfirm: () -> Unit) {
    val notice = TestRelease.notice
    Surface(Modifier.fillMaxSize(), color = AppBackground) {}
    Dialog(onDismissRequest = {}, properties = DialogProperties(
        dismissOnClickOutside = false, usePlatformDefaultWidth = false,
    )) {
        Surface(
            Modifier.padding(20.dp).widthIn(max = 460.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.large, color = AppSurface,
        ) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(notice.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(14.dp))
                    Text(notice.body, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                }
                Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth()) { Text("我知道了") }
            }
        }
    }
}
