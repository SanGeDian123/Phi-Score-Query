package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.plcliangpicup.phigrosscore.data.smoothArtworkBlur
import kotlin.math.roundToInt

internal val BpBackground = Color(0xFF070912)
internal val BpPanelColor = Color(0xF00E1422)
internal val BpSheetColor = Color(0xFF090D1D)
internal val BpText = Color(0xFFF6FBFF)
internal val BpMuted = Color(0xFFAAB5C8)
internal val BpLine = Color(0xFF2D374A)
internal val BpCyan = Color(0xFF67E7FF)
internal val BpRed = Color(0xFFFF6178)
internal val BpGreen = Color(0xFF93FFBC)
internal val BpYellow = Color(0xFFFFE477)
internal val BpShape = RoundedCornerShape(8.dp)
private val BpColors = darkColorScheme(
    primary = BpCyan, onPrimary = BpBackground,
    secondary = BpYellow, onSecondary = BpBackground,
    primaryContainer = Color(0xFF1A3E50), onPrimaryContainer = BpCyan,
    secondaryContainer = Color(0xFF39321D), onSecondaryContainer = BpYellow,
    error = BpRed, onError = BpBackground,
    background = BpBackground, onBackground = BpText,
    surface = BpPanelColor, onSurface = BpText,
    surfaceVariant = Color(0xFF171F32), onSurfaceVariant = BpMuted,
    outline = Color(0xFF607089), outlineVariant = BpLine,
)

private class BpBackdrop {
    var openWindows by mutableIntStateOf(0)
}

private val LocalBpBackdrop = staticCompositionLocalOf<BpBackdrop?> { null }

@Composable
internal fun BpBlurBehindWindow(visible: Boolean = true) {
    val backdrop = LocalBpBackdrop.current
    if (visible && backdrop != null) {
        DisposableEffect(backdrop) {
            backdrop.openWindows++
            onDispose { backdrop.openWindows-- }
        }
    }
}

@Composable
internal fun BpScene(content: @Composable () -> Unit) {
    val backdrop = remember { BpBackdrop() }
    MaterialTheme(colorScheme = BpColors, typography = MaterialTheme.typography, shapes = Shapes(
        small = BpShape, medium = BpShape, large = BpShape, extraLarge = BpShape,
    )) {
        BpBackdropLayer(backdrop.openWindows > 0) {
            Box(Modifier.fillMaxSize().background(BpBackground).clipToBounds()) {
                Canvas(Modifier.matchParentSize()) {
                    if (size.isEmpty()) return@Canvas
                    drawRect(Brush.linearGradient(listOf(Color(0xFF0E1726), BpBackground, Color(0xFF080E19))))
                    val spacing = 46.dp.toPx()
                    for (x in 0..(size.width / spacing).toInt()) {
                        drawLine(Color.White.copy(alpha = .035f), Offset(x * spacing, 0f), Offset(x * spacing, size.height))
                    }
                    for (y in 0..(size.height / spacing).toInt()) {
                        drawLine(Color.White.copy(alpha = .035f), Offset(0f, y * spacing), Offset(size.width, y * spacing))
                    }
                    drawRect(Brush.radialGradient(listOf(BpCyan.copy(alpha = .14f), Color.Transparent),
                        center = Offset(size.width * .20f, size.height * .08f), radius = size.width * .62f))
                    drawRect(Brush.radialGradient(listOf(Color(0x20FF75BD), Color.Transparent),
                        center = Offset(size.width * .88f, size.height * .18f), radius = size.width * .52f))
                }
                CompositionLocalProvider(LocalContentColor provides BpText, LocalBpBackdrop provides backdrop, content = content)
            }
        }
    }
}

@Composable
private fun BpBackdropLayer(blurred: Boolean, content: @Composable () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val radius by animateDpAsState(if (blurred) 16.dp else 0.dp, appTween(140), label = "bp-backdrop-blur")
        Box(Modifier.fillMaxSize().blur(radius)) { content() }
    } else {
        val layer = rememberGraphicsLayer()
        val radiusPx = with(LocalDensity.current) { 12.dp.toPx() }
        var snapshot by remember(blurred) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(blurred, radiusPx) {
            if (blurred) {
                try {
                    val source = layer.toImageBitmap().asAndroidBitmap()
                    snapshot = withContext(Dispatchers.Default) {
                        val scale = (420f / maxOf(source.width, source.height)).coerceAtMost(1f)
                        val thumbnail = Bitmap.createScaledBitmap(source,
                            (source.width * scale).roundToInt().coerceAtLeast(1),
                            (source.height * scale).roundToInt().coerceAtLeast(1), true)
                        smoothArtworkBlur(thumbnail, (radiusPx * scale).roundToInt().coerceAtLeast(1)).asImageBitmap()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IllegalStateException) {
                    // Keep the modal's scrim if the scene layer has not drawn yet.
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }) { content() }
            snapshot?.let { Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds) }
        }
    }
}

@Composable
internal fun BpPanel(
    modifier: Modifier = Modifier,
    tint: Color = BpLine,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), shape = BpShape, color = BpPanelColor, contentColor = BpText,
        border = BorderStroke(1.dp, tint)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun BpPrimary(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = BpShape, colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF5DDBF3), contentColor = Color(0xFF051622),
            disabledContainerColor = Color(0xFF233548), disabledContentColor = BpMuted,
        )) {
        Text(text, fontWeight = FontWeight.Bold)
    }
}
