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
fun mediaPicker(model: AppModel, what: String, onDone: () -> Unit = {}): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.act {
            val m = model.io { model.banner.copy(uri, what) }
            model.banner.use(m, what)
            onDone()
        }
    }
    val kind = if (what == Banner.BANNER) PickVisualMedia.ImageAndVideo else PickVisualMedia.ImageOnly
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

/** Across the top of Home: the picture, the user's name and what's in their library. */
@Composable
fun HomeBanner(model: AppModel, albums: List<Album>, playlists: List<Playlist>, downloads: List<Download>) {
    val look = model.look
    val tall = with(androidx.compose.ui.platform.LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * (look.bannerH / 100f)
    val newest = remember(albums) { albums.filter { it.thumb.isNotEmpty() }.maxByOrNull { it.added } }
    var menu by remember { mutableStateOf(false) }
    val pick = mediaPicker(model, Banner.BANNER)
    val face = mediaPicker(model, Banner.FACE)
    Box(Modifier.fillMaxWidth().height(maxOf(tall, 150.dp))) {
        // It fades into the page.
        BannerMedia(
            model.banner.media, newest, look.bannerPos,
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.45f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            },
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Colors.bg.copy(alpha = 0.75f))))
        Box(Modifier.align(Alignment.TopEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f))) {
            Action(Icons.More, "Banner options", tint = Color.White) { menu = true }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = gap), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Me(model)
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                Fact(Icons.Album, count(albums.size, "album")) { model.openMain(Page.Library()) }
                Fact(Icons.Artist, count(albums.distinctBy { it.artist }.size, "artist")) { model.openMain(Page.Library(LibraryTab.ARTISTS)) }
                if (playlists.isNotEmpty()) Fact(Icons.Playlist, count(playlists.size, "playlist")) { model.openMain(Page.Playlists) }
                if (downloads.isNotEmpty()) Fact(Icons.Download, "%,d downloaded".format(downloads.size)) { model.openMain(Page.Downloads) }
            }
        }
    }
    if (menu) {
        Menu(
            "Banner", "",
            listOf(
                MenuItem(Icons.Image, "Picture or video", about = "From this phone. A video plays silently.", onClick = pick),
                MenuItem(Icons.Artist, "Your picture", about = "The round one beside your name", onClick = face),
                MenuItem(Icons.Palette, "More banner settings", about = "Its height, and the part of it that shows") { model.open(Page.Customize("banner")) },
                MenuItem(Icons.Close, "Hide the banner") {
                    model.customize { it.copy(banner = false) }
                    model.say("The banner is off. Customize brings it back.") { model.customize { it.copy(banner = true) } }
                },
            ),
            { menu = false },
        )
    }
}

@Composable
private fun Fact(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) = Row(
    Modifier.clip(CircleShape).background(Colors.active.copy(alpha = 0.8f)).clickable(onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 12.dp),
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    Icon(icon, null, Modifier.size(16.dp), tint = Colors.text)
    Text(text, style = MaterialTheme.typography.labelLarge, color = Colors.text)
}

@Composable
private fun Me(model: AppModel) {
    val account by model.account.collectAsState()
    val me = (account as? Load.Ready)?.value
    val plex = model.parts.settings.plex
    val name = me?.name?.ifEmpty { null } ?: plex.serverName.ifEmpty { "Plexora" }
    val via = when (plex.serverVia) { "home" -> "At home"; "outside" -> "Away from home"; "relay" -> "Through Plex's relay"; else -> "" }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(Colors.accent).clickable(onClickLabel = "Your stats") { model.open(Page.Stats) }, contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), color = Colors.onAccent, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            val picture: Any? = model.banner.face?.file ?: me?.thumb?.ifEmpty { null }
            if (picture != null) AsyncImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column {
            Text(greeting(), style = MaterialTheme.typography.labelLarge, color = Colors.text)
            Text(name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 1, color = Colors.text)
            OneLine(listOf(plex.serverName, via).filter { it.isNotEmpty() && it != name }.joinToString(" • "), color = Colors.text, small = true)
        }
    }
}
