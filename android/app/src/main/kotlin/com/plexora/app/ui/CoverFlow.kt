package com.plexora.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** Covers to flick through, the middle one facing you. A tap on one at a side brings it to the middle, on the middle one opens it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CoverFlow(cards: List<Card>, title: String, size: Float) {
    if (cards.isEmpty()) return
    val pager = rememberPagerState { cards.size }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<Card?>(null) }
    Column(Modifier.padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        SectionTitle(title, Modifier.padding(horizontal = gap))
        BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
            val room = maxWidth
            val w = min(room * 0.5f, 220.dp) * size
            val step = w * 0.3f
            val px = with(LocalDensity.current) { w.toPx() }
            HorizontalPager(
                pager, Modifier.fillMaxWidth().height(w * 1.5f),
                contentPadding = PaddingValues(horizontal = ((room - step) / 2).coerceAtLeast(0.dp)),
                pageSize = PageSize.Fixed(step), beyondViewportPageCount = 2,
                flingBehavior = PagerDefaults.flingBehavior(pager, PagerSnapDistance.atMost(12)),
                // (while the list gets shorter, the pager asks for ones that are gone)
                key = { cards.getOrNull(it)?.key ?: it },
            ) { i ->
                val c = cards.getOrNull(i) ?: return@HorizontalPager
                fun away() = i - pager.currentPage - pager.currentPageOffsetFraction
                Box(Modifier.zIndex(-abs(i - pager.currentPage).toFloat()).fillMaxSize(), Alignment.Center) {
                    Column(
                        Modifier.requiredWidth(w).graphicsLayer {
                            val d = away()
                            // How far beside the middle: a gap to the first, and less between those after it.
                            val x = if (abs(d) <= 1) d * 0.8f else sign(d) * (0.8f + (abs(d) - 1) * 0.3f)
                            translationX = (x - d * 0.3f) * px
                            rotationY = -sign(d) * abs(d).coerceAtMost(1f) * 58f
                            cameraDistance = 14f
                            val scale = 1.12f - 0.12f * abs(d).coerceAtMost(1f)
                            scaleX = scale
                            scaleY = scale
                        },
                    ) {
                        CoverImage(
                            c.thumb, 400,
                            Modifier.requiredSize(w).semantics { contentDescription = c.title }
                                .combinedClickable(onLongClick = if (c.menu == null) null else ({ menu = c })) { if (i == pager.currentPage) c.open() else scope.launch { pager.animateScrollToPage(i) } },
                            placeholder = c.icon,
                        )
                        // Its reflection.
                        Box(Modifier.size(w, w * 0.24f).clipToBounds(), Alignment.TopCenter) {
                            Box(Modifier.requiredSize(w, w * 0.24f), Alignment.TopCenter) {
                                CoverImage(c.thumb, 400, Modifier.requiredSize(w).graphicsLayer { translationY = w.toPx() * 0.38f; scaleY = -1f; alpha = 0.35f }, placeholder = c.icon)
                            }
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Colors.bg.copy(alpha = 0.2f), Colors.bg))))
                        }
                    }
                }
            }
        }
        cards.getOrNull(pager.currentPage)?.let { c ->
            OneLine(c.title, Modifier.padding(horizontal = gap), bold = true)
            OneLine(c.about.ifEmpty { " " }, Modifier.padding(horizontal = gap), Colors.text2, small = true)
        }
    }
    menu?.let { c -> c.menu?.invoke { menu = null } }
}
