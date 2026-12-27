package com.plexora.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Reading Plex's answers. Fields come and go between server versions, and numbers are sometimes
// text, so anything missing or of another shape reads as empty rather than failing.

internal val json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

internal fun JsonElement?.at(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)

internal val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray) ?: emptyList()

/** Text or a number as text; "" for anything else. */
internal val JsonElement?.text: String
    get() = if (this is JsonPrimitive && this !is JsonNull && (isString || content != "true" && content != "false")) content else ""

internal val JsonElement?.number: Double? get() = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }

internal val JsonElement?.long: Long get() = number?.toLong() ?: 0

/** Plex writes these as true, 1 or "1". */
internal val JsonElement?.flag: Boolean get() = this is JsonPrimitive && (content == "true" || content == "1")

/** The items of a Plex answer. */
internal val JsonElement?.metadata: List<JsonElement> get() = this["MediaContainer"]["Metadata"].items
