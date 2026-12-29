package com.plexora.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private class Line(val path: String, val filled: Boolean = false, val width: Float = 1.6f)

private fun icon(vararg lines: Line): Lazy<ImageVector> = lazy {
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        for (l in lines) addPath(
            pathData = addPathNodes(l.path),
            fill = if (l.filled) SolidColor(Color.White) else null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = l.width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()
}

/** Plexora's icons, the same drawings as on Windows (ui/js/01-base.js). */
object Icons {
    val Home by icon(Line("M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"))
    val Download by icon(Line("M12 4v11m0 0-4.5-4.5M12 15l4.5-4.5"), Line("M5 19.5h14"))
    val Album by icon(
        Line("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0z"),
        Line("M9.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z"),
        Line("M12 6.5A5.5 5.5 0 0 0 6.5 12"),
    )
    val Artist by icon(
        Line("M12 3h0a3 3 0 0 1 3 3v5a3 3 0 0 1 -3 3h-0a3 3 0 0 1 -3 -3v-5a3 3 0 0 1 3 -3z"),
        Line("M5 11a7 7 0 0 0 14 0M12 18v3M8.5 21h7"),
    )
    val Tracks by icon(
        Line("M9 18V5l11-2v13"),
        Line("M4 18a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z"),
        Line("M15 16a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0z"),
    )
    val Playlist by icon(Line("M4 6h11M4 11h11M4 16h6"), Line("M19 9v8"), Line("M15 17.5a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z"))
    val Plex by icon(Line("M8 4h4l5 8-5 8H8l5-8z"))
    val Settings by icon(
        Line("M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z"),
        Line("M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"),
    )
    val Search by icon(Line("M4 11a7 7 0 1 0 14 0a7 7 0 1 0 -14 0z"), Line("m20 20-3.5-3.5"))
    val Back by icon(Line("m15 18-6-6 6-6"))
    val Plus by icon(Line("M12 5v14M5 12h14"))
    val Edit by icon(Line("M4 20h4L19 9l-4-4L4 16z"))
    val Trash by icon(Line("M4 7h16M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13"))
    val Menu by icon(Line("M4 7h16M4 12h16M4 17h16"))
    val Play by icon(Line("M7 4.5v15l12.5-7.5z", filled = true))
    val Pause by icon(
        Line("M7.7 4.5h1.6a1.2 1.2 0 0 1 1.2 1.2v12.6a1.2 1.2 0 0 1 -1.2 1.2h-1.6a1.2 1.2 0 0 1 -1.2 -1.2v-12.6a1.2 1.2 0 0 1 1.2 -1.2z", filled = true),
        Line("M14.7 4.5h1.6a1.2 1.2 0 0 1 1.2 1.2v12.6a1.2 1.2 0 0 1 -1.2 1.2h-1.6a1.2 1.2 0 0 1 -1.2 -1.2v-12.6a1.2 1.2 0 0 1 1.2 -1.2z", filled = true),
    )
    val Previous by icon(Line("M18 6v12l-9-6z"), Line("M6 6v12"))
    val Next by icon(Line("M6 6v12l9-6z"), Line("M18 6v12"))
    val PreviousSolid by icon(Line("M18 6v12l-9-6z", filled = true), Line("M6 6v12"))
    val NextSolid by icon(Line("M6 6v12l9-6z", filled = true), Line("M18 6v12"))
    val Shuffle by icon(
        Line("M3 7h3.5a4 4 0 0 1 3.3 1.7l4.4 6.6a4 4 0 0 0 3.3 1.7H21"),
        Line("M3 17h3.5a4 4 0 0 0 3.3-1.7M14.2 8.7A4 4 0 0 1 17.5 7H21"),
        Line("m18 4 3 3-3 3M18 14l3 3-3 3"),
    )
    /** Two songs crossing. */
    val Mix by icon(Line("M3 7c5 0 5.5 10 9 10s4-10 9-10"), Line("M3 17c5 0 5.5-10 9-10s4 10 9 10"))
    val Repeat by icon(Line("M4 11V9a3 3 0 0 1 3-3h13"), Line("m17 3 3 3-3 3"), Line("M20 13v2a3 3 0 0 1-3 3H4"), Line("m7 21-3-3 3-3"))
    val RepeatOne by icon(
        Line("M4 11V9a3 3 0 0 1 3-3h13"),
        Line("m17 3 3 3-3 3"),
        Line("M20 13v2a3 3 0 0 1-3 3H4"),
        Line("m7 21-3-3 3-3"),
        Line("M11 10.5l1.5-1v5"),
    )
    val Star by icon(Line("M12 3.6l2.6 5.3 5.8.85-4.2 4.1 1 5.8L12 16.9l-5.2 2.75 1-5.8-4.2-4.1 5.8-.85z"))
    val Queue by icon(Line("M4 6h12M4 11h12M4 16h7"), Line("M15 14.5v6l4.5-3z"))
    val Dj by icon(
        Line("M4 15v-3a8 8 0 0 1 16 0v3"),
        Line("M4.5 14h1.5a1.5 1.5 0 0 1 1.5 1.5v4a1.5 1.5 0 0 1-1.5 1.5h-1.5a1.5 1.5 0 0 1-1.5-1.5v-4a1.5 1.5 0 0 1 1.5-1.5z"),
        Line("M18 14h1.5a1.5 1.5 0 0 1 1.5 1.5v4a1.5 1.5 0 0 1-1.5 1.5h-1.5a1.5 1.5 0 0 1-1.5-1.5v-4a1.5 1.5 0 0 1 1.5-1.5z"),
    )
    val Chart by icon(Line("M5 20v-8M10 20V5M15 20v-6M20 20V9"))
    val History by icon(Line("M3.5 12a8.5 8.5 0 1 0 2.5-6L3.5 8.5"), Line("M3.5 4v4.5H8"), Line("M12 7.5V12l3 2"))
    val Sparkle by icon(
        Line("M12 3.5l1.9 5.6 5.6 1.9-5.6 1.9-1.9 5.6-1.9-5.6-5.6-1.9 5.6-1.9z"),
        Line("M19 15.5l.7 2 2 .7-2 .7-.7 2-.7-2-2-.7 2-.7z"),
    )
    val Image by icon(
        Line("M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z"),
        Line("M7 10a2 2 0 1 0 4 0a2 2 0 1 0-4 0z"),
        Line("m21 16-5-5-9 9"),
    )
    val Share by icon(Line("M12 15V3m0 0L7 8m5-5 5 5"), Line("M5 14v5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5"))
    val Copies by icon(Line("M9 7.5h10a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5H9a1.5 1.5 0 0 1-1.5-1.5V9A1.5 1.5 0 0 1 9 7.5z"), Line("M4 16.5V5.5A1.5 1.5 0 0 1 5.5 4h11"))
    val Globe by icon(Line("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0z"), Line("M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"))
    val Heart by icon(Line("M12 20s-7.5-4.6-7.5-10.2A4.2 4.2 0 0 1 12 7.3a4.2 4.2 0 0 1 7.5 2.5C19.5 15.4 12 20 12 20z"))
    val Drop by icon(Line("M12 3.500s6 6.400 6 10.700a6 6 0 0 1-12 0C6 9.900 12 3.500 12 3.500z"))
    val Tag by icon(Line("M4 4h7.500l8.500 8.500-7.500 7.500L4 11.500z"), Line("M7.500 8.500a1 1 0 1 0 2 0a1 1 0 1 0 -2 0z"))
    val Pin by icon(Line("M9 3.5h6l-1 5.5 3.5 3v2h-11v-2L10 9z"), Line("M12 14v6.5"))
    val Bookmark by icon(Line("M6.5 4h11v16.5L12 16.3l-5.5 4.2z"))
    val People by icon(
        Line("M5.5 8a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0z"),
        Line("M2.5 20v-1.5a5 5 0 0 1 5-5h3a5 5 0 0 1 5 5V20"),
        Line("M16 4.8a3.5 3.5 0 0 1 0 6.4M18 13.9a5 5 0 0 1 3.5 4.6V20"),
    )
    val Cast by icon(
        Line("M3 8.5V6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-6"),
        Line("M3 12a8 8 0 0 1 8 8M3 16a4 4 0 0 1 4 4"),
        Line("M3.2 19.8h.1"),
    )
    val Phone by icon(Line("M9.5 2.5h5A2.5 2.5 0 0 1 17 5v14a2.5 2.5 0 0 1-2.5 2.5h-5A2.5 2.5 0 0 1 7 19V5a2.5 2.5 0 0 1 2.5-2.5z"), Line("M11 18.5h2"))
    val Speaker by icon(
        Line("M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z"),
        Line("M9 14a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z"),
        Line("M11 7.5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0z"),
    )
    val Volume by icon(Line("M4 10v4h4l5 4V6L8 10z"), Line("M16.5 9a4 4 0 0 1 0 6M19 6.5a7.5 7.5 0 0 1 0 11"))
    val Bell by icon(Line("M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 1.5h-15zM10 20.5a2.2 2.2 0 0 0 4 0"))
    val Sync by icon(Line("M4 12a8 8 0 0 1 14-5.3L20 9M20 4v5h-5"), Line("M20 12a8 8 0 0 1-14 5.3L4 15M4 20v-5h5"))
    val Moon by icon(Line("M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5z"))
    val Blank by icon(Line("M12 12"))
    val Forward by icon(Line("m9 18 6-6-6-6"))
    val Right by icon(Line("m9 5 7 7-7 7"))
    val Library by icon(Line("M5 4v16M9.5 4v16"), Line("m14 4.6 5 14.8"))
    val Price by icon(Line("M3.5 12V4.5a1 1 0 0 1 1-1H12l8.5 8.5-8.5 8.5z"), Line("M6.5 8a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0z"))
    val Layers by icon(Line("m12 3.5 8.5 4.5-8.5 4.5L3.5 8z"), Line("m3.5 12.5 8.5 4.5 8.5-4.5"), Line("m3.5 16.5 8.5 4.5 8.5-4.5"))
    val Smile by icon(Line("M3.5 12a8.5 8.5 0 1 0 17 0a8.5 8.5 0 1 0 -17 0z"), Line("M8.5 14.2a4.5 4.5 0 0 0 7 0"), Line("M9.2 9.6h.01M14.8 9.6h.01", width = 2.4f))
    val Calendar by icon(Line("M5.5 5h13a2 2 0 0 1 2 2v11.5a2 2 0 0 1 -2 2h-13a2 2 0 0 1 -2 -2v-11.5a2 2 0 0 1 2 -2z"), Line("M3.5 10h17M8 3v4M16 3v4"))
    val List by icon(Line("M9 6h11M9 12h11M9 18h11"), Line("M4.5 6h.01M4.5 12h.01M4.5 18h.01", width = 2.6f))
    val Link by icon(Line("M10 14a4.5 4.5 0 0 0 6.4 0l3-3a4.5 4.5 0 0 0-6.4-6.4l-1.2 1.2"), Line("M14 10a4.5 4.5 0 0 0-6.4 0l-3 3a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2"))
    val Video by icon(Line("M4.5 6h9a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-9a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2z"), Line("m15.5 10.5 6-3.5v10l-6-3.5z"))
    val Pulse by icon(Line("M3 12h4l2.5-7 5 14 2.5-7h4"))
    val Stop by icon(Line("M8.5 7h7a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1 -1.5 1.5h-7a1.5 1.5 0 0 1 -1.5 -1.5v-7a1.5 1.5 0 0 1 1.5 -1.5z"))
    val Clock by icon(Line("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0z"), Line("M12 7v5l3 2"))
    val Minus by icon(Line("M5 12h14"))
    val Equalizer by icon(
        Line("M4 7h9M17 7h3M4 12h3M11 12h9M4 17h11M19 17h1"),
        Line("M13 7a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z"),
        Line("M7 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z"),
        Line("M15 17a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z"),
    )
    val Wifi by icon(Line("M2.5 9a14 14 0 0 1 19 0M5.5 12.5a9.5 9.5 0 0 1 13 0M8.6 15.9a5 5 0 0 1 6.8 0"), Line("M12 19.5h.01", width = 2.6f))
    val Levels by icon(Line("M5 20v-6M10 20V6M15 20v-9M20 20V9"))
    val MoreV by icon(Line("M12 5h.01M12 12h.01M12 19h.01", width = 3.2f))
    val Expand by icon(Line("M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"))
    val Collapse by icon(Line("M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5"))
    val Bars by icon(Line("M4 20v-5M8 20V9M12 20V4M16 20v-8M20 20v-3"))
    val PlaylistAdd by icon(Line("M4 6h12M4 11h12M4 16h7"), Line("M18 13v8M14 17h8"))
    val Related by icon(Line("M3.5 12a5.5 5.5 0 1 0 11 0a5.5 5.5 0 1 0 -11 0z"), Line("M9.5 12a5.5 5.5 0 1 0 11 0a5.5 5.5 0 1 0 -11 0z"))
    val Folder by icon(Line("M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"))
    val Device by icon(
        Line("M8.5 2.5h7a2.5 2.5 0 0 1 2.5 2.5v14a2.5 2.5 0 0 1 -2.5 2.5h-7a2.5 2.5 0 0 1 -2.5 -2.5v-14a2.5 2.5 0 0 1 2.5 -2.5z"),
        Line("M9 15a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z"),
        Line("M9.5 6.5h5"),
    )
    val Import by icon(Line("M12 3v12m0 0-4-4m4 4 4-4"), Line("M4 15v3a3 3 0 0 0 3 3h10a3 3 0 0 0 3-3v-3"))
    val Cleanup by icon(Line("M12 3l1.8 4.2L18 9l-4.2 1.8L12 15l-1.8-4.2L6 9l4.2-1.8z"), Line("M19 15l.8 1.7 1.7.8-1.7.8L19 20l-.8-1.7-1.7-.8 1.7-.8z"))
    val Output by icon(Line("M5 4h14a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2z"), Line("M8 20h8M12 16v4"))
    val Eject by icon(Line("M5 15h14L12 6z"), Line("M5 19h14"))
    val Copy by icon(Line("M11 9h7a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z"), Line("M15 9V5a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h3"))
    val Undo by icon(Line("M4 9h10.5a5.5 5.5 0 0 1 0 11H8"), Line("M8 5 4 9l4 4"))
    val Grip by icon(Line("M9 6h.01M9 12h.01M9 18h.01M15 6h.01M15 12h.01M15 18h.01", width = 3.2f))
    val HeartFull by icon(Line("M12 20s-7.5-4.6-7.5-10.2A4.2 4.2 0 0 1 12 7.3a4.2 4.2 0 0 1 7.5 2.5C19.5 15.4 12 20 12 20z", filled = true))
    val PinFull by icon(Line("M9 3.5h6l-1 5.5 3.5 3v2h-11v-2L10 9z", filled = true), Line("M12 14v6.5"))
    val Close by icon(Line("M6 6l12 12M18 6 6 18"))
    val Up by icon(Line("m6 15 6-6 6 6"))
    val Palette by icon(
        Line("M12 3a9 9 0 1 0 0 18c1.2 0 2-.9 2-2 0-.5-.2-1-.5-1.3-.3-.4-.5-.8-.5-1.3 0-1.1.9-1.9 2-1.9h2a4 4 0 0 0 4-4C21 6.5 17 3 12 3z"),
        Line("M6.3 11.5a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0zM8.8 7.5a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0zM13.3 7.5a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0z"),
    )
    val Grid by icon(Line("M5.5 4h4A1.5 1.5 0 0 1 11 5.5v4A1.5 1.5 0 0 1 9.5 11h-4A1.5 1.5 0 0 1 4 9.5v-4A1.5 1.5 0 0 1 5.5 4zM14.5 4h4A1.5 1.5 0 0 1 20 5.5v4a1.5 1.5 0 0 1-1.5 1.5h-4A1.5 1.5 0 0 1 13 9.5v-4A1.5 1.5 0 0 1 14.5 4zM5.5 13h4a1.5 1.5 0 0 1 1.5 1.5v4A1.5 1.5 0 0 1 9.5 20h-4A1.5 1.5 0 0 1 4 18.5v-4A1.5 1.5 0 0 1 5.5 13zM14.5 13h4a1.5 1.5 0 0 1 1.5 1.5v4a1.5 1.5 0 0 1-1.5 1.5h-4a1.5 1.5 0 0 1-1.5-1.5v-4a1.5 1.5 0 0 1 1.5-1.5z"))
    val Down by icon(Line("m6 9 6 6 6-6"))
    val Lyrics by icon(
        Line("M5.5 4h13A1.5 1.5 0 0 1 20 5.5v9a1.5 1.5 0 0 1-1.5 1.5H10l-4.5 4v-4A1.5 1.5 0 0 1 4 14.5v-9A1.5 1.5 0 0 1 5.5 4z"),
        Line("M8 8.5h8M8 12h5"),
    )
    val More by icon(Line("M5 12h.01M12 12h.01M19 12h.01", width = 3.2f))
    val Check by icon(Line("m5 12.5 4.5 4.5L19 7"))
    val StarFull by icon(Line("M12 3.6l2.6 5.3 5.8.85-4.2 4.1 1 5.8L12 16.9l-5.2 2.75 1-5.8-4.2-4.1 5.8-.85z", filled = true))
    val StarHalf by icon(Line("M12 3.6l2.6 5.3 5.8.85-4.2 4.1 1 5.8L12 16.9l-5.2 2.75 1-5.8-4.2-4.1 5.8-.85z"), Line("M12 3.6v13.3l-5.2 2.75 1-5.8-4.2-4.1 5.8-.85z", filled = true))
}
