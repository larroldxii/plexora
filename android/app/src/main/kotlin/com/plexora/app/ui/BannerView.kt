package com.plexora.app.ui

import android.graphics.Matrix
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import com.plexora.core.Look
import kotlin.math.roundToInt
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Banner
import com.plexora.app.Cover
import com.plexora.app.Load
import com.plexora.app.LibraryTab
import com.plexora.app.Media
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.Download
import com.plexora.core.Playlist
import java.io.ByteArrayInputStream
import java.time.LocalTime

/** Lets the user pick a picture (or for the banner, a video too) from the phone. */
@Composable
fun mediaPicker(
    model: AppModel, what: String,
    kind: PickVisualMedia.VisualMediaType = if (what == Banner.BANNER) PickVisualMedia.ImageAndVideo else PickVisualMedia.ImageOnly,
    onDone: () -> Unit = {},
): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.act {
            val m = model.io { model.banner.copy(uri, what) }
            model.banner.use(m, what)
            onDone()
        }
    }
    return { launcher.launch(PickVisualMediaRequest(kind)) }
}

/** The one behind a link. */
fun AppModel.bannerFrom(link: String) = act {
    val m = io { parts.online.media(link).let { (bytes, type) -> banner.keep(ByteArrayInputStream(bytes), type, Banner.BANNER) } }
    banner.use(m, Banner.BANNER)
    customize { it.copy(banner = true) }
}

/** A picture of the user's own from behind a link, for [what] (see [Banner]). */
fun AppModel.pictureFrom(link: String, what: String) = act {
    val m = io { parts.online.media(link).let { (bytes, type) -> banner.keep(ByteArrayInputStream(bytes), type, what) } }
    banner.use(m, what)
}

/** The banner's picture or video, or the newest album's cover without one. */
@Composable
fun BannerMedia(media: Media?, newest: Album?, pos: Int, modifier: Modifier = Modifier) {
    val at = BiasAlignment(0f, pos / 50f - 1)
    when {
        media == null -> AsyncImage(Cover(newest?.thumb.orEmpty(), 1200), null, modifier, alignment = at, contentScale = ContentScale.Crop)
        media.video -> SilentVideo(media, pos, modifier)
        else -> AsyncImage(media.file, null, modifier, alignment = at, contentScale = ContentScale.Crop)
    }
}

/** Plays round and round without its sound, while it's on screen. */
@Composable
private fun SilentVideo(media: Media, pos: Int, modifier: Modifier) {
    val context = LocalContext.current
    var size by remember(media) { mutableStateOf(VideoSize.UNKNOWN) }
    val player = remember(media) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(media.file)))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            // (nothing of its sound, so it never takes the speaker from the music)
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
            addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) { size = videoSize }
            })
            prepare()
        }
    }
    androidx.compose.runtime.DisposableEffect(player) { onDispose { player.release() } }
    LifecycleStartEffect(player) {
        player.play()
        onStopOrDispose { player.pause() }
    }
    fun fit(v: TextureView) {
        if (size.width == 0 || v.width == 0) return
        val scale = maxOf(v.width / (size.width * size.pixelWidthHeightRatio), v.height / size.height.toFloat())
        val w = size.width * size.pixelWidthHeightRatio * scale
        val h = size.height * scale
        v.setTransform(Matrix().apply {
            setScale(w / v.width, h / v.height)
            postTranslate((v.width - w) / 2, (v.height - h) * pos / 100)
        })
    }
    val refit by androidx.compose.runtime.rememberUpdatedState<(TextureView) -> Unit>(::fit)
    Box(modifier.clipToBounds()) {
        AndroidView(
            { context ->
                TextureView(context).apply {
                    player.setVideoTextureView(this)
                    addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> refit(v as TextureView) }
                }
            },
            Modifier.fillMaxSize(), update = ::fit,
        )
    }
}

private fun greeting(hour: Int = LocalTime.now().hour) = when {
    hour < 5 -> "Up late"
    hour < 12 -> "Good morning"
    hour < 18 -> "Good afternoon"
    else -> "Good evening"
}

/** The room the top bar takes with the banner under it, and the status bar's part of that. */
private val meSize: Float @Composable get() = (LocalConfiguration.current.screenWidthDp * 0.056f).coerceIn(22f, 36f)

/**
 * Across the top of Home, fading into the page: the picture, the user with their server, and what's in their
 * library (.hbanner in ui/styles.css). With glass it's [under] the top bar, clear until it has scrolled away.
 */
@Composable
fun HomeBanner(model: AppModel, albums: List<Album>, playlists: List<Playlist>, downloaded: Int, under: UnderTop?, scroll: LazyListState) {
    val look = model.look
    val narrow = LocalNarrow.current
    val bar = LocalBars.current.calculateTopPadding()
    val me = (46 + maxOf(68f, 46 + 1.1f * meSize)).dp
    val upstairs = under != null && narrow && look.navStyle == "bar"
    val least = if (upstairs) maxOf(40.dp, me + 16.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding() - bar) else me + 20.dp
    val tall = maxOf(least, with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * (look.bannerH / 100f))
    val over = ((tall - least) * 0.5f).coerceIn(0.dp, if (narrow) 48.dp else 64.dp)
    val newest = remember(albums) { albums.filter { it.thumb.isNotEmpty() }.maxByOrNull { it.added } }
    if (under != null) {
        val density = LocalDensity.current
        val ends = with(density) { (tall - minOf(70.dp, (tall + bar) * 0.2f)).toPx() }
        LaunchedEffect(ends, scroll) { snapshotFlow { scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset > ends }.collect { under.solid = it } }
    }
    val songs = remember(albums) { albums.sumOf { it.songs } }
    Box(
        // (the page's first section starts over its faded end)
        Modifier.layout { m, c ->
            val h = (tall + bar).roundToPx()
            val p = m.measure(c.copy(minHeight = h, maxHeight = h))
            layout(p.width, h - over.roundToPx()) { p.place(0, 0) }
        }.fillMaxWidth().clipToBounds(),
    ) {
        BannerMedia(
            model.banner.media, newest, look.bannerPos,
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.38f to Color.Black, 0.66f to Color.Black.copy(alpha = 0.6f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            },
        )
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = pageSide).padding(bottom = over + 10.dp), Arrangement.spacedBy(14.dp)) {
            Me(model, if (upstairs) Modifier.padding(end = 92.dp) else Modifier)
            // (what doesn't fit whole is left out)
            FlowRow(Modifier.height(32.dp).clipToBounds(), Arrangement.spacedBy(if (narrow) 6.dp else 8.dp), Arrangement.spacedBy(8.dp)) {
                Fact(Icons.Album, count(albums.size, "album"))
                Fact(Icons.Artist, count(albums.distinctBy { it.artist }.size, "artist"))
                if (songs > 0) Fact(Icons.Tracks, count(songs, "song"))
                if (playlists.isNotEmpty()) Fact(Icons.Playlist, count(playlists.size, "playlist"))
                if (downloaded > 0) Fact(Icons.Download, "%,d downloaded".format(downloaded))
            }
        }
    }
}

/** The banner's ⋮: what it shows and how. */
@Composable
internal fun BannerMenu(model: AppModel, onHeight: () -> Unit, onClose: () -> Unit) {
    var linking by remember { mutableStateOf(false) }
    val done = {
        model.say("That's the banner now.")
        onClose()
    }
    val picture = mediaPicker(model, Banner.BANNER, PickVisualMedia.ImageOnly, done)
    val video = mediaPicker(model, Banner.BANNER, PickVisualMedia.VideoOnly, done)
    val face = mediaPicker(model, Banner.FACE, onDone = onClose)
    if (linking) return NameDialog("Banner from a link", "", "Use it", onClose, label = "A link to an image, GIF or video") { model.bannerFrom(it.trim()) }
    Menu(
        "Banner", "",
        buildList {
            add(MenuItem(Icons.Image, "Image or GIF", about = "From this device", stays = true, onClick = picture))
            add(MenuItem(Icons.Video, "Video", about = "Plays silently, on a loop", stays = true, onClick = video))
            add(MenuItem(Icons.Link, "Paste a link", about = "To an image, GIF or video online", stays = true) { linking = true })
            if (model.banner.media != null) add(MenuItem(Icons.Album, "Use the newest album cover", about = "Instead of yours") { model.banner.use(null, Banner.BANNER) })
            add(MenuItem(Icons.Image, "Your picture", about = "The round one beside your name", stays = true, onClick = face))
            add(MenuItem(Icons.Expand, "Height", about = "Drag a slider and watch it change", onClick = onHeight))
            add(MenuItem(Icons.Palette, "More banner settings", about = "Customize › Home banner") { model.open(Page.Customize("banner")) })
            add(MenuItem(Icons.Close, "Hide the banner") {
                model.customize { it.copy(banner = false) }
                model.say("The banner is off. Customize › Home banner brings it back.") { model.customize { it.copy(banner = true) } }
            })
        },
        onClose,
    )
}

/** The banner's height, set on Home itself: a slider under the top bar (.hb-adjust). */
@Composable
internal fun BannerHeight(model: AppModel, onClose: () -> Unit) = Box(Modifier.fillMaxSize().padding(top = LocalBars.current.calculateTopPadding() + 10.dp, start = 12.dp, end = 12.dp), Alignment.TopCenter) {
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.widthIn(max = 440.dp).fillMaxWidth().shadow(14.dp, shape).clip(shape).background(Color(0xF0121214)).border(1.dp, Color.White.copy(alpha = 0.14f), shape).padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Words("Height", size = 13f, weight = 600, color = Color.White)
        Slide(model.look.bannerH.toFloat(), Look.BANNER_H.first.toFloat()..Look.BANNER_H.last.toFloat(), "Banner height", Modifier.weight(1f)) { v -> model.customize { it.copy(bannerH = v.roundToInt()) } }
        Words("${model.look.bannerH}%", size = 13f, color = Color.White.copy(alpha = 0.8f))
        Btn("Done", kind = Kind.PRIMARY, small = true, onClick = onClose)
    }
}

/** The library's size: a label, not a button. */
@Composable
private fun Fact(icon: ImageVector, text: String) = Row(
    Modifier.height(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.42f)).border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape).padding(horizontal = if (LocalNarrow.current) 10.dp else 13.dp),
    Arrangement.spacedBy(if (LocalNarrow.current) 5.dp else 7.dp), Alignment.CenterVertically,
) {
    Icon(icon, null, Modifier.size(if (LocalNarrow.current) 15.dp else 16.dp), Color.White)
    Words(text, size = 13f, weight = 600, color = Color.White, lines = 1)
}

/** The user: their picture, a greeting, their name, and the server with how it's reached. */
@Composable
private fun Me(model: AppModel, modifier: Modifier) {
    val account by model.account.collectAsState()
    val plex = model.parts.settings.plex
    val name = (account as? Load.Ready)?.value?.name?.ifEmpty { null } ?: plex.serverName.ifEmpty { "Plexora" }
    val via = when (plex.serverVia) { "home" -> "At home"; "outside" -> "Away from home"; "relay" -> "Through Plex's relay"; else -> "" }
    val shadow = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 2f), 24f))
    Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        MyPicture(model, 68.dp, 2.dp)
        Column {
            Words(greeting(), size = 12.5f, weight = 600, color = Color.White.copy(alpha = 0.85f), style = shadow)
            Words(name, Modifier.padding(top = 1.dp, bottom = 3.dp), meSize, 700, Color.White, 1, 1.1f, style = shadow)
            val dot = if (plex.serverVia == "relay") Color(0xFFF5B700) else Color(0xFF3DDC84)
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(13.dp).clip(CircleShape).background(dot.copy(alpha = 0.25f)), Alignment.Center) { Box(Modifier.size(7.dp).clip(CircleShape).background(dot)) }
                Words(listOf(plex.serverName.ifEmpty { "Plex" }, via).filter { it.isNotEmpty() }.joinToString(" • "), size = 13f, color = Color.White.copy(alpha = 0.85f), lines = 1, style = shadow)
            }
        }
    }
}
