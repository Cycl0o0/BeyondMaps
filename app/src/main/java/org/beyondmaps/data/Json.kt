package org.beyondmaps.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.clean
import java.time.Instant
import java.time.OffsetDateTime

// Reading answers: a field that is missing or of another type is null, never a failure.

internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
internal operator fun JsonElement?.get(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)

internal val JsonElement?.list: List<JsonElement> get() = this as? JsonArray ?: emptyList()

/** A text, cleaned for display; numbers are read as text too. */
internal val JsonElement?.str: String? get() = (this as? JsonPrimitive)?.contentOrNull.clean()
internal val JsonElement?.num: Double? get() = (this as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
internal val JsonElement?.int: Int? get() = num?.toInt()
internal val JsonElement?.bool: Boolean get() = (this as? JsonPrimitive)?.booleanOrNull == true

/** A `[longitude, latitude]` pair. */
internal val JsonElement?.lonLat: LatLon? get() = LatLon.of(this[1].num, this[0].num)

internal fun instant(text: String?): Instant? = text?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
