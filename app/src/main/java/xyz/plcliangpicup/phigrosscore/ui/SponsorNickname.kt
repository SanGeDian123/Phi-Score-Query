package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow

@Composable
internal fun sponsorGold(): Color =
    if (AppSurface.luminance() < .5f) Color(0xFFF6CA70) else Color(0xFF8A5800)

@Composable
internal fun SponsorNickname(
    name: String,
    sponsorHighlight: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    fontWeight: FontWeight? = null,
    maxLines: Int = 1,
) {
    Text(
        name,
        modifier,
        color = if (sponsorHighlight) sponsorGold() else Color.Unspecified,
        style = style,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}
