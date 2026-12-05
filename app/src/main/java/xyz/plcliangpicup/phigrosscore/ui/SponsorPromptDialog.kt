package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider

// The brand site's --theme-color and --theme-color-deep.
private val AfdianPurple = Color(0xFF946CE6)
private val AfdianDeepPurple = Color(0xFF7E5FD9)
private val AfdianLightPurple = Color(0xFFBDA3FF)

@Composable
internal fun afdianActionColor(): Color =
    if (AppSurface.luminance() < .5f) AfdianLightPurple else AfdianDeepPurple

@Composable
internal fun SupportUsDialog(
    onDismiss: () -> Unit,
    onSupport: () -> Unit,
) {
    // Keep the closing action through a rotation so a tap still opens the link once.
    var openLink by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val reveal = remember { Animatable(0f) }
    val dismiss by rememberUpdatedState(onDismiss)
    val support by rememberUpdatedState(onSupport)

    LaunchedEffect(openLink) {
        val action = openLink
        if (action == null) {
            reveal.animateTo(1f, appTween(360))
        } else {
            reveal.animateTo(0f, appTween(160))
            if (action) support() else dismiss()
        }
    }

    Dialog(onDismissRequest = { if (openLink == null) openLink = false }) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val dim = .48f * reveal.value
        val darkSurface = AppSurface.luminance() < .5f
        val illustrationPurple = if (darkSurface) AfdianLightPurple else AfdianPurple
        val actionPurple = afdianActionColor()
        SideEffect {
            window?.setWindowAnimations(0)
            window?.setDimAmount(dim)
        }
        Surface(
            modifier = Modifier.widthIn(max = 370.dp).fillMaxWidth().graphicsLayer {
                val progress = reveal.value
                alpha = (progress / .78f).coerceAtMost(1f)
                scaleX = .97f + .03f * progress
                scaleY = scaleX
                translationY = 8.dp.toPx() * (1f - progress)
                clip = progress < 1f
                if (clip) {
                    val radius = 28.dp.toPx()
                    val insetFraction = .42f * (1f - progress)
                    shape = GenericShape { size, _ ->
                        val inset = size.height * insetFraction
                        val cornerRadius = CornerRadius(minOf(radius, size.height * .5f - inset))
                        addRoundRect(RoundRect(Rect(0f, inset, size.width, size.height - inset), cornerRadius))
                    }
                }
            },
            shape = RoundedCornerShape(28.dp),
            color = AppSurface,
            border = BorderStroke(1.dp, illustrationPurple.copy(alpha = .24f)),
            shadowElevation = 14.dp,
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SponsorIllustration(illustrationPurple, reveal = { reveal.value })
                Spacer(Modifier.height(20.dp))
                Text(
                    "支持我们",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "赞助用于 PSQ 开发与服务器维护。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppTextMuted,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Surface(
                    color = sponsorGold().copy(alpha = .09f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("赞助者特权", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        SponsorNickname("玩家昵称", sponsorHighlight = true, fontWeight = FontWeight.SemiBold)
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf(
                                "公开昵称显示为金色，可在设置中关闭。",
                                "昵称列入「关于」页的赞助者名单。",
                                "优先安排实现新功能或优化建议。",
                            ).forEach { perk ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("·", color = sponsorGold(), style = MaterialTheme.typography.bodySmall)
                                    Text(perk, style = MaterialTheme.typography.bodySmall, color = AppTextMuted)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { openLink = true },
                    enabled = openLink == null,
                    colors = ButtonDefaults.buttonColors(containerColor = AfdianDeepPurple, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text("前往爱发电")
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                TextButton(
                    onClick = { openLink = false },
                    enabled = openLink == null,
                    colors = ButtonDefaults.textButtonColors(contentColor = actionPurple),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) { Text("关闭") }
            }
        }
    }
}

@Composable
private fun SponsorIllustration(accent: Color, reveal: () -> Float) {
    Box(
        modifier = Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(19.dp))
            .background(Brush.linearGradient(listOf(accent.copy(alpha = .15f), accent.copy(alpha = .04f)))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            for (inset in listOf(0.dp, 22.dp, 44.dp)) {
                val margin = inset.toPx()
                val width = size.width * .67f + margin * 2
                val height = size.height * .57f + margin * 2
                drawRoundRect(
                    color = accent.copy(alpha = .16f),
                    topLeft = Offset(center.x - width / 2, center.y - height / 2),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(height / 2),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            drawCircle(accent.copy(alpha = .5f), radius = 3.dp.toPx(), center = Offset(size.width * .21f, size.height * .52f))
            drawCircle(accent.copy(alpha = .28f), radius = 2.dp.toPx(), center = Offset(size.width * .78f, size.height * .72f))
        }
        Box(
            modifier = Modifier.size(60.dp).graphicsLayer {
                scaleX = .82f + .18f * reveal()
                scaleY = scaleX
            }.background(accent.copy(alpha = .17f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.VolunteerActivism, contentDescription = null, tint = accent, modifier = Modifier.size(30.dp))
        }
    }
}
