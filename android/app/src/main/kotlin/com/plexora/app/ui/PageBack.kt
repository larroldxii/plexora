package com.plexora.app.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Cover

/** What's behind an album's, artist's or playlist's page: its picture, blurred, or a colour from it. */
@Composable
fun PageBack(model: AppModel, thumb: String) {
    val how = model.look.plBg
    if (how == "plain" || thumb.isEmpty()) return
    if (how == "fade" || Build.VERSION.SDK_INT < 31) {
        // (Android blurs from version 12 on)
        val c = coverColor(LocalContext.current, thumb)
        Box(Modifier.fillMaxWidth().height(if (how == "wash") 900.dp else 420.dp).background(Brush.verticalGradient(0f to Color.Transparent, 0.08f to c.copy(alpha = 0.7f), 1f to Color.Transparent)))
        return
    }
    val size = if (how == "wash") Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(380.dp)
    AsyncImage(
        Cover(thumb, 200), null,
        size.graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
            alpha = if (how == "wash") 0.35f else 0.55f
        }.drawWithContent {
            drawContent()
            if (how != "wash") drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.12f to Color.Black, 0.3f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
        }.blur(48.dp),
        contentScale = ContentScale.Crop,
    )
}
