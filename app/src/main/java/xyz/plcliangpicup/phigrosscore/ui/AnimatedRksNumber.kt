package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import java.util.Locale

// A small overshoot gives the incoming digit a soft landing, without a long spring tail.
private val RksDigitLanding = CubicBezierEasing(.2f, .85f, .25f, 1.12f)

/** Animate changed digits; callers can opt into smooth decreases as well. */
@Composable
internal fun AnimatedRksNumber(
    value: Double,
    fontSize: TextUnit,
    color: Color = LocalContentColor.current,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fractionDigits: Int = 4,
    animateDecrease: Boolean = false,
    initialValue: Double? = null,
) {
    val formatted = remember(value, fractionDigits) { String.format(Locale.US, "%.${fractionDigits}f", value) }
    // One clock per number, and none at rest. Keep the last committed string for rapid refreshes.
    val last = remember(fractionDigits) {
        LastNumber(initialValue?.let { String.format(Locale.US, "%.${fractionDigits}f", it) } ?: formatted)
    }
    val previous = remember(formatted, fractionDigits) { last.text }
    SideEffect { last.text = formatted }
    val direction = if (previous == formatted) 0 else if (value > previous.toDouble()) 1 else -1
    val rolling = direction > 0 || (direction < 0 && animateDecrease)
    val clock = remember(formatted, fractionDigits) { if (rolling) Animatable(0f) else null }
    val stagger = 14
    val duration = 220
    val total = duration + stagger * formatted.lastIndex
    if (clock != null) {
        LaunchedEffect(clock) { clock.animateTo(1f, appTween(total, easing = LinearEasing)) }
    }
    val moving by remember(clock) { derivedStateOf { clock != null && clock.value < 1f } }
    val style = LocalTextStyle.current.merge(TextStyle(
        fontFamily = AppNumericFont, fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight,
    ))
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val digitWidth = remember(measurer, style, density) {
        with(density) {
            ('0'..'9').maxOf { measurer.measure(it.toString(), style).size.width }.toDp()
        }
    }
    val decimalWidth = remember(measurer, style, density) {
        with(density) { measurer.measure(".", style).size.width.toDp() }
    }
    Row(
        Modifier.clearAndSetSemantics { text = AnnotatedString(formatted) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        formatted.forEachIndexed { index, digit ->
            val width = if (digit == '.') decimalWidth else digitWidth
            val old = previous.getOrNull(index + previous.length - formatted.length)
            if (!moving || old == digit || clock == null) {
                Text(digit.toString(), Modifier.width(width), style = style, color = color, textAlign = TextAlign.Center)
            } else {
                fun progress() = ((clock.value * total - index * stagger) / duration).coerceIn(0f, 1f)
                Box(Modifier.width(width).clipToBounds()) {
                    if (old != null) {
                        Text(old.toString(), Modifier.width(width).graphicsLayer {
                            val t = progress()
                            translationY = -direction * size.height * EnterEasing.transform(t)
                            alpha = (1f - t * 1.8f).coerceAtLeast(0f)
                        }, style = style, color = color, textAlign = TextAlign.Center)
                    }
                    Text(digit.toString(), Modifier.width(width).graphicsLayer {
                        val t = progress()
                        val remaining = 1f - RksDigitLanding.transform(t)
                        translationY = direction * size.height * remaining
                        alpha = (t * 2.6f).coerceAtMost(1f)
                        scaleX = 1f - .07f * remaining
                        scaleY = scaleX
                    }, style = style, color = color, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

private class LastNumber(var text: String)
