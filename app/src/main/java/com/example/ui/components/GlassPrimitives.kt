package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AppleBlueBlob
import com.example.ui.theme.AppleGlassBorder
import com.example.ui.theme.AppleGlassWhite
import com.example.ui.theme.AppleOffWhite
import com.example.ui.theme.AppleSkyBlob
import com.example.ui.theme.CriticalRed
import com.example.ui.theme.CriticalRedBorder
import com.example.ui.theme.EmeraldAvailable
import com.example.ui.theme.InkSecondary

@Composable
fun AmbientAppleBackdrop(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(AppleOffWhite)
    ) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(AppleBlueBlob, Color.Transparent),
                center = Offset(size.width * 0.15f, size.height * 0.14f),
                radius = size.width * 0.65f
            ),
            radius = size.width * 0.65f,
            center = Offset(size.width * 0.15f, size.height * 0.14f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(AppleSkyBlob, Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.82f),
                radius = size.width * 0.72f
            ),
            radius = size.width * 0.72f,
            center = Offset(size.width * 0.88f, size.height * 0.82f)
        )
    }
}

@Composable
fun GlassSurfaceCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = AppleGlassWhite,
    borderColor: Color = AppleGlassBorder,
    content: @Composable () -> Unit
) {
    Surface(
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.2.dp, borderColor),
        modifier = modifier.shadow(
            elevation = 16.dp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = 0.08f),
            spotColor = Color.Black.copy(alpha = 0.08f)
        ),
        content = content
    )
}

@Composable
fun CriticalGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    content: @Composable () -> Unit
) {
    Surface(
        shape = shape,
        color = Color(0xF7FFF7F7),
        border = BorderStroke(1.5.dp, CriticalRedBorder),
        modifier = modifier.shadow(
            elevation = 22.dp,
            shape = shape,
            ambientColor = CriticalRed.copy(alpha = 0.25f),
            spotColor = CriticalRed.copy(alpha = 0.25f)
        ),
        content = content
    )
}

@Composable
fun PulsingLiveDot(
    color: Color = EmeraldAvailable,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "live_dot")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.22f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_alpha"
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = alpha * 0.35f))
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
    }
}

data class SegmentItem<T>(
    val value: T,
    val label: String,
    val activeColor: Color,
    val testTag: String
)

@Composable
fun <T> IosSegmentedControl(
    items: List<SegmentItem<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    lockedToSelected: Boolean = false,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color(0x161D1D1F),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            items.forEach { item ->
                val isSelected = item.value == selected
                val isEnabled = !lockedToSelected || isSelected
                val bg by animateColorAsState(
                    targetValue = if (isSelected) item.activeColor else Color.Transparent,
                    animationSpec = tween(220),
                    label = "seg_bg"
                )
                val fg by animateColorAsState(
                    targetValue = if (isSelected) Color.White else InkSecondary,
                    animationSpec = tween(220),
                    label = "seg_fg"
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .alpha(if (isEnabled) 1f else 0.42f)
                        .clip(RoundedCornerShape(50))
                        .background(bg)
                        .clickable(enabled = isEnabled) { onSelect(item.value) }
                        .testTag(item.testTag)
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
