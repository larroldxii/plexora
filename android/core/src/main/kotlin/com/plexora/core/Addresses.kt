package com.plexora.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.InetAddress

/** How an address reaches the server. */
enum class Via(val id: String) {
    HOME("home"),
    OUTSIDE("outside"),

    /** Plex's relay: slow, and it won't send the original files. */
    RELAY("relay"),
}

internal fun cleanUrl(url: String): String = url.trim().trimEnd('/')

private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

/** Whether an IP address, written out, is on the home network (or this device). */
private fun isHomeIp(ip: String): Boolean {
    // (only ever a literal address, so nothing is looked up)
    if (!IPV4.matches(ip) && !ip.contains(':')) return false
    val a = try {
        InetAddress.getByName(ip)
    } catch (e: java.net.UnknownHostException) {
        return false
    }
    val uniqueLocal = a !is Inet4Address && (a.address[0].toInt() and 0xfe) == 0xfc
    return a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || uniqueLocal
}

/** A private IP address, written out or as Plex's `192-168-1-20.<id>.plex.direct` name for one. */
internal fun isHomeUrl(url: String): Boolean {
    val host = url.trim().toHttpUrlOrNull()?.host ?: return false
    if (host == "localhost" || isHomeIp(host)) return true
    return host.endsWith(".plex.direct") && isHomeIp(host.substringBefore('.').replace('-', '.'))
}

/** Judged from the address alone, for one typed in. Plex's relay listens on 8443. */
internal fun viaOf(url: String): Via {
    if (isHomeUrl(url)) return Via.HOME
    val u = url.trim().toHttpUrlOrNull()
    return if (u != null && u.host.endsWith(".plex.direct") && u.port == 8443) Via.RELAY else Via.OUTSIDE
}

/** How much an address is wanted (0 is most). */
internal fun PlexSettings.rank(via: Via): Int {
    val remote = connect == "remote"
    return when (via) {
        Via.RELAY -> 2
        Via.HOME -> if (remote) 1 else 0
        Via.OUTSIDE -> if (remote) 0 else 1
    }
}

internal val PlexSettings.currentVia: Via get() = Via.entries.find { it.id == serverVia } ?: viaOf(serverUrl)

internal fun PlexSettings.knownHomeUrls(): List<String> =
    (homeUrls + cleanUrl(serverUrlBefore)).filter(::isHomeUrl).distinct()

internal fun PlexSettings.rememberHome(url: String): PlexSettings {
    val u = cleanUrl(url)
    return if (isHomeUrl(u)) copy(homeUrls = (listOf(u) + (homeUrls - u)).take(4)) else this
}
