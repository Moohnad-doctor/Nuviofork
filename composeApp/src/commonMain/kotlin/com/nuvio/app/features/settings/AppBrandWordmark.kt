package com.nuvio.app.features.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight

@Composable
internal fun AppBrandWordmark(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    icon: AppIconOption? = null,
) {
    BoxWithConstraints(modifier = modifier) {
        val brandHeight = this@BoxWithConstraints.maxHeight
        val markSize = brandHeight * 0.72f
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(brandHeight * 0.16f),
        ) {
            Box(
                modifier = Modifier
                    .size(markSize)
                    .clip(RoundedCornerShape(markSize * 0.30f))
                    .background(Color(0xFF070A19)),
                contentAlignment = Alignment.Center,
            ) {
                CineFlowMark(
                    modifier = Modifier.size(markSize * 0.92f),
                    contentDescription = contentDescription,
                )
            }
            Text(
                text = "CineFlow",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = (brandHeight.value * 0.60f).sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.45f).sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CineFlowMark(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Canvas(modifier) {
        val scale = size.minDimension / 108f
        val ribbon = Path().apply {
            moveTo(76f * scale, 20f * scale)
            cubicTo(64f * scale, 10f * scale, 49f * scale, 9f * scale, 36f * scale, 16f * scale)
            cubicTo(20f * scale, 24f * scale, 11f * scale, 39f * scale, 12f * scale, 56f * scale)
            cubicTo(13f * scale, 75f * scale, 24f * scale, 90f * scale, 41f * scale, 96f * scale)
            cubicTo(57f * scale, 102f * scale, 75f * scale, 95f * scale, 87f * scale, 80f * scale)
            lineTo(76f * scale, 71f * scale)
            cubicTo(68f * scale, 82f * scale, 56f * scale, 86f * scale, 45f * scale, 81f * scale)
            cubicTo(33f * scale, 76f * scale, 27f * scale, 66f * scale, 27f * scale, 54f * scale)
            cubicTo(27f * scale, 42f * scale, 33f * scale, 32f * scale, 44f * scale, 27f * scale)
            cubicTo(54f * scale, 22f * scale, 66f * scale, 24f * scale, 73f * scale, 32f * scale)
            close()
        }
        drawPath(
            path = ribbon,
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFFB06BFF),
                    Color(0xFF655BFF),
                    Color(0xFF16DCEB),
                ),
                start = Offset(18f * scale, 12f * scale),
                end = Offset(88f * scale, 96f * scale),
            ),
        )

        val perforations = listOf(
            31f to 29f, 43f to 23f, 56f to 21f, 67f to 27f,
            33f to 75f, 46f to 83f, 59f to 85f, 72f to 78f,
        )
        perforations.forEach { (x, y) ->
            drawRoundRect(
                color = Color(0xFF070A19),
                topLeft = Offset(x * scale, y * scale),
                size = Size(5.4f * scale, 7.2f * scale),
                cornerRadius = CornerRadius(1.7f * scale, 1.7f * scale),
            )
        }

        val play = Path().apply {
            moveTo(45f * scale, 37f * scale)
            lineTo(45f * scale, 71f * scale)
            lineTo(74f * scale, 54f * scale)
            close()
        }
        drawPath(
            path = play,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFF5F4FF), Color(0xFFBDFBFF)),
                start = Offset(45f * scale, 37f * scale),
                end = Offset(74f * scale, 71f * scale),
            ),
        )
    }
}

@Composable
internal fun PreloadAppBrandWordmark() = Unit
