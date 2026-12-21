package com.nuvio.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun AppBrandWordmark(
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") contentDescription: String? = null,
    @Suppress("UNUSED_PARAMETER") icon: AppIconOption? = null,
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
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(markSize * 0.74f),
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
internal fun PreloadAppBrandWordmark() = Unit
