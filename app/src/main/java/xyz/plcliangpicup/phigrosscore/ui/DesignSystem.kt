package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

internal val AppContentMaxWidth = 1_040.dp
internal val AppReadableMaxWidth = 760.dp
internal val AppPageHorizontalPadding = 20.dp
internal val AppSectionSpacing = 14.dp

// Use the duration requested at the call site. Compose also applies the OS motion scale.
private val StandardEasing = CubicBezierEasing(.22f, 0f, .2f, 1f)
internal val EnterEasing = CubicBezierEasing(.16f, .75f, .25f, 1f)
internal val ExitEasing = CubicBezierEasing(.4f, 0f, .9f, .55f)

internal fun <T> appTween(
    durationMillis: Int = 300,
    delayMillis: Int = 0,
    easing: Easing = StandardEasing,
): TweenSpec<T> = tween(durationMillis, delayMillis, easing)

internal fun <T> appSpring(
    dampingRatio: Float = .9f,
    stiffness: Float = 500f,
    visibilityThreshold: T? = null,
): SpringSpec<T> = spring(
    dampingRatio = dampingRatio.coerceAtLeast(.85f),
    stiffness = stiffness,
    visibilityThreshold = visibilityThreshold,
)

@Composable
internal fun InAppUnreadDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(AppDanger),
    )
}

/** A restrained physical response shared by tappable surfaces. */
@Composable
internal fun Modifier.appPressMotion(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = .985f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) tween(75, easing = EnterEasing)
            else spring(dampingRatio = .9f, stiffness = 850f),
        label = "surface-press",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

// Read by nested destinations without changing their saveable-state keys.
internal val LocalNewUi = compositionLocalOf { true }

// Keep just the selected page mounted, even during rapid taps or back navigation.
@Composable
internal fun <T> PageTransition(
    targetState: T,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    direction: (T, T) -> Int,
    content: @Composable (T) -> Unit,
) {
    Box(modifier.destinationMotion(targetState, if (compact) 6 else 10, direction)) {
        key(targetState) { content(targetState) }
    }
}

// Retain the last committed value without scheduling a second composition on every switch.
private class PreviousDestination<T>(var value: T)

// Move the current list only. Keeping two large lists alive during a tab change
// would also double the number of pending cover requests.
@Composable
internal fun Modifier.tabContentMotion(index: Int): Modifier {
    return destinationMotion(index, 8) { from, to -> to.compareTo(from) }
}

@Composable
private fun <T> Modifier.destinationMotion(target: T, distanceDp: Int, direction: (T, T) -> Int): Modifier {
    val previous = remember { PreviousDestination(target) }
    // Seed the layer before its first draw. An effect that snaps after composition
    // can briefly show the new content at rest before jumping to the start.
    val offset = remember(target) {
        val from = previous.value
        Animatable(if (from == target) 0f else direction(from, target).toFloat())
    }
    SideEffect { previous.value = target }
    LaunchedEffect(offset) {
        if (offset.value != 0f) offset.animateTo(0f, tween(175, easing = EnterEasing))
    }
    return graphicsLayer {
        translationX = distanceDp.dp.toPx() * offset.value
    }
}

// Read the animated inset during measurement so its frames do not recompose the page tree.
internal fun Modifier.navigationInset(bottom: () -> Dp): Modifier = layout { measurable, constraints ->
    val inset = bottom().roundToPx().coerceIn(0, constraints.maxHeight)
    val page = measurable.measure(constraints.offset(vertical = -inset))
    layout(page.width, page.height + inset) { page.placeRelative(0, 0) }
}

// Reserve the final row size from frame one. Never hide a recycled row during a fling.
@Composable
internal fun ListEntryMotion(index: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (index !in 0..4) {
        Box(modifier) { content() }
        return
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) {
        progress.animateTo(1f, appTween(175, delayMillis = index * 12, easing = EnterEasing))
    }
    Box(modifier.graphicsLayer {
        alpha = .78f + .22f * progress.value
        translationY = 6.dp.toPx() * (1f - progress.value)
    }) { content() }
}
