package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.*
import xyz.plcliangpicup.phigrosscore.data.B30Snapshot
import java.io.File
import kotlin.math.sin

@Composable
internal fun RankingPoster(
    image: File?, cacheKey: String, label: String, snapshot: B30Snapshot?,
    generating: Boolean, seconds: Int, onZoom: () -> Unit,
) {
    val context = LocalContext.current
    AnimatedContent(
        targetState = generating,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppSurface),
        transitionSpec = {
            (fadeIn(tween(260, delayMillis = if (targetState) 180 else 80)) togetherWith
                fadeOut(tween(220))).using(SizeTransform { _, _ -> tween(320) })
        }, label = "ranking poster",
    ) { waiting ->
        if (waiting) {
            GenerationCards(snapshot, label, seconds)
        } else if (image != null) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(image)
                    .memoryCacheKey("$cacheKey-${image.lastModified()}-${image.length()}").build(),
                contentDescription = "$label 成绩图",
                modifier = Modifier.fillMaxWidth().clickable(enabled = !generating, onClick = onZoom),
                contentScale = ContentScale.FillWidth,
            )
        }
    }
}

internal fun nextGenerationCovers(ids: List<String>, previous: List<String>): List<String> {
    val pool = ids.distinct().filter(String::isNotBlank)
    val fresh = (pool - previous.toSet()).shuffled()
    return (fresh + (pool - fresh.toSet()).shuffled()).take(3)
}

private val CoverShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    moveTo(.29f * size.width, 0f)
    lineTo(size.width, 0f)
    lineTo(.71f * size.width, size.height)
    lineTo(0f, size.height)
    close()
}

@Composable
private fun GenerationCards(snapshot: B30Snapshot?, label: String, seconds: Int) {
    val context = LocalContext.current
    val ids = remember(snapshot) {
        val items = snapshot?.items.orEmpty()
        (items.filter { it.section == "AP" }.take(3) + items.filter { it.section == "BEST" }.take(27))
            .map { it.songId }.distinct()
    }
    var cards by remember(ids) { mutableStateOf<List<ImageBitmap>>(emptyList()) }
    LaunchedEffect(ids) {
        if (ids.isEmpty()) return@LaunchedEffect
        var previous = emptyList<String>()
        var due = 0L
        while (isActive) {
            val group = nextGenerationCovers(ids, previous)
            val decoded = group.map { id ->
                async {
                    val request = lowArtworkRequest(context, id, illustrationUrl(id))
                    val result = context.imageLoader.execute(request) as? SuccessResult
                    (result?.drawable as? BitmapDrawable)?.bitmap?.asImageBitmap()
                }
            }.awaitAll().filterNotNull()
            delay((due - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (decoded.isNotEmpty() && decoded.size >= cards.size) cards = decoded
            previous = group
            if (ids.size <= 3 && decoded.size == ids.size) break
            due = SystemClock.elapsedRealtime() + 5000
            delay(4000) // Prefetch the next set one second before the transition.
        }
    }
    val loop = rememberInfiniteTransition(label = "generation")
    val phase by loop.animateFloat(0f, 6.2831855f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "float")
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(cards.isNotEmpty()) {
        if (cards.isNotEmpty()) entrance.animateTo(1f, tween(660, easing = LinearEasing))
    }
    val accent = AppAccent
    BoxWithConstraints(Modifier.fillMaxWidth().height(if (label.startsWith("Best")) 320.dp else 460.dp)
        .background(Brush.radialGradient(listOf(accent.copy(alpha = .14f), Color.Transparent))),
        contentAlignment = Alignment.Center) {
        val unit = minOf(maxWidth / 338f, 1.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (cards.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(unit * 182), contentAlignment = Alignment.Center) {
                    val center = cards.size / 2
                    (cards.indices.filter { it != center } + center).forEach { i ->
                        key(i) {
                            val middle = i == center
                            Box(Modifier.size(unit * 108, unit * 140).graphicsLayer {
                                val progress = LinearOutSlowInEasing.transform(((entrance.value - i * .12f) / .76f).coerceIn(0f, 1f))
                                translationX = unit.toPx() * ((i - cards.lastIndex / 2f) * 77 - (1 - progress) * 110)
                                translationY = unit.toPx() * ((if (middle) -5 else 11) + 4 * sin(phase - i * 1.2f))
                                scaleX = if (middle) 1.13f else .93f
                                scaleY = scaleX
                                alpha = progress
                                shape = CoverShape
                                clip = true
                            }) {
                                AnimatedContent(cards[i], transitionSpec = {
                                    fadeIn(tween(580, delayMillis = i * 75)) togetherWith
                                        fadeOut(tween(1, delayMillis = 580 + i * 75))
                                }, label = "cover") { bitmap ->
                                    Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                repeat(5) { i ->
                    Box(Modifier.padding(horizontal = 1.dp).size(2.dp, 15.dp).graphicsLayer {
                        scaleY = .62f + .36f * sin(phase * 3 - i * 1.25f)
                    }.background(accent, RoundedCornerShape(1.dp)))
                }
                Spacer(Modifier.width(9.dp))
                Text("正在生成 $label", fontSize = 14.sp)
                Spacer(Modifier.width(8.dp))
                Text("$seconds 秒", color = AppTextMuted, fontSize = 12.sp)
            }
        }
    }
}
