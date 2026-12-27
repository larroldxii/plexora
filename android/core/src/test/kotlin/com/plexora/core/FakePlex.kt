package com.plexora.core

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** Stands in for the Keystore: reversible, and different per device. */
class FakeBox(private val device: Byte = 1) : SecretBox {
    override fun seal(plain: ByteArray) = byteArrayOf(device) + plain.map { (it.toInt() xor 0x5a).toByte() }
    override fun open(sealed: ByteArray) =
        if (sealed.firstOrNull() == device) sealed.drop(1).map { (it.toInt() xor 0x5a).toByte() }.toByteArray() else null
}

fun tempDir(): File = Files.createTempDirectory("plexora").toFile().apply { deleteOnExit() }

/** Answers with [body], or 404 when that's null, and keeps what it was asked. */
class FakePlex(private val body: (RecordedRequest) -> String?) : AutoCloseable {
    val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val b = body(request) ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(b)
            }
        }
        start()
    }
    val url: String = "http://127.0.0.1:${server.port}"

    fun client(plexTv: String = url, change: (PlexSettings) -> PlexSettings = { it }): PlexClient {
        val store = SettingsStore(File(tempDir(), "settings.json"), FakeBox())
        store.update { change(it.copy(token = "tok", serverUrl = url, serverId = "srv", sectionKey = "1")) }
        return PlexClient(store, "0.0.1", plexTv = plexTv)
    }

    /** Other sites, answered here too: "https://site/x" is asked as "/site/x". */
    fun online(plex: PlexClient) = Online(plex, "1") { url + "/" + it.substringAfter("://") }

    override fun close() = server.shutdown()
}

val RecordedRequest.route: String get() = "$method ${requestUrl!!.encodedPath}"
fun RecordedRequest.param(name: String): String? = requestUrl!!.queryParameter(name)

fun song(key: Int, title: String = "Song $key") = Track(key = "$key", title = title, artist = "Someone")
