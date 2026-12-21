package org.beyondmaps.map

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Http
import org.beyondmaps.data.MapView
import org.beyondmaps.data.ServiceException
import java.io.File
import java.io.IOException
import java.time.Year

class Keys(val mapbox: String, val here: String, val tomtom: String, val esri: String)

/**
 * Why a base map cannot be shown: its service has no key, Mapbox's token is not there for the software that draws it, or
 * its style is not in this build, which cannot fetch it.
 */
enum class Lack { Key, Token, Style }

/**
 * The official vector styles of HERE, TomTom and Esri, which the Mapbox renderer draws like its own: HERE "Berlin",
 * TomTom "street light / dark", "ArcGIS Navigation", each by day and by night.
 */
class BaseStyles(
    private val http: Http,
    private val keys: Keys,
    private val language: () -> String,
    private val asset: (String) -> String,
    /** The base maps this build offers (`maps` in local.properties), the first being the one to fall back on. */
    val offered: List<BaseMap> = BaseMap.entries,
    /** Where a style the app fetched by itself is kept; null for an app that fetches none. */
    private val kept: File? = null,
) {
    private val cache = HashMap<String, String>()

    /** HERE's style is not this project's to hand on: a build has it only when it was fetched (`:app:hereStyle`). */
    private val hereStyle by lazy { runCatching { asset(HERE_STYLE.format("day")) }.isSuccess }

    /**
     * Mapbox's SDK draws every base map, and makes no map at all without Mapbox's token: with the key of another service
     * alone, its map waits for that token too.
     */
    val starts: Boolean get() = keys.mapbox.isNotEmpty()

    /** No base map of this build has what it takes: there is nothing to draw. */
    val none: Boolean get() = offered.none(::available)

    /**
     * The base map drawn for the one that was chosen: itself when the build offers it and it lacks nothing, else the first
     * that does. With none, Mapbox's, which stays empty.
     */
    fun shown(chosen: BaseMap): BaseMap = chosen.takeIf(::available) ?: offered.firstOrNull(::available) ?: BaseMap.Mapbox

    /** What a base map lacks to be shown; null when it lacks nothing. */
    fun lack(base: BaseMap): Lack? = when {
        when (base) {
            BaseMap.Mapbox -> keys.mapbox
            BaseMap.Here -> keys.here
            BaseMap.TomTom -> keys.tomtom
            BaseMap.Esri -> keys.esri
        }.isEmpty() -> Lack.Key
        !starts -> Lack.Token
        // Without it in the build, the app asks HERE for it with the key it has, where it has a place to keep it.
        base == BaseMap.Here && !hereStyle && kept == null -> Lack.Style
        else -> null
    }

    fun available(base: BaseMap): Boolean = base in offered && lack(base) == null

    /** What must be written on the map for each service. Mapbox's own logo and notice are drawn by its SDK. */
    fun credit(base: BaseMap, view: MapView): String? = when (base) {
        BaseMap.Mapbox -> null
        BaseMap.Here -> "© ${Year.now()} HERE"
        BaseMap.TomTom -> "© TomTom © OpenStreetMap"
        BaseMap.Esri -> if (view == MapView.Satellite) "Powered by Esri · Vantor, Earthstar Geographics" else "Powered by Esri · TomTom, Garmin, © OpenStreetMap"
    }

    suspend fun json(base: BaseMap, view: MapView, dark: Boolean): String {
        val key = "$base-${view == MapView.Satellite}-$dark-${language()}"
        cache[key]?.let { return it }
        val style = when (base) {
            BaseMap.Mapbox -> throw ServiceException(Failure.BadRequest, "Mapbox")
            BaseMap.Here -> if (view == MapView.Satellite) hereSatellite() else here(dark)
            BaseMap.TomTom -> tomtom(view, dark)
            BaseMap.Esri -> esri(view, dark)
        }
        return style.toString().also { cache[key] = it }
    }

    private suspend fun fetch(source: String, url: String, query: Map<String, String?>, key: String): JsonObject {
        if (key.isEmpty()) throw ServiceException(Failure.NoKey, source)
        return http.json(source, Http.get(url, query), key) as? JsonObject ?: throw ServiceException(Failure.BadAnswer, source)
    }

    /**
     * The style and its font come with the app: HERE serves them from an address of its own (assets.vector.hereapi.com)
     * that lists of trackers block. Only the tiles are asked for. The style is HERE's own: the build fetches it
     * (`:app:hereStyle`). An app built without it asks that address once, with the key it has, and keeps the answer.
     */
    private suspend fun here(dark: Boolean): JsonElement {
        if (keys.here.isEmpty()) throw ServiceException(Failure.NoKey, "HERE")
        val text = hereStyle(if (dark) "night" else "day")
        val style = Http.JSON.parseToJsonElement(text.replace("{key}", keys.here).replace("name:en", "name:${language()}")) as? JsonObject ?: throw ServiceException(Failure.BadAnswer, "HERE")
        // Its tiles with the key, wherever the style left it out; its letters from the app.
        val keyed = rewrite(style) { url -> if ("hereapi.com/" in url && !url.contains("apikey=", ignoreCase = true)) url + (if ('?' in url) "&" else "?") + "apikey=${keys.here}" else url } as JsonObject
        return JsonObject(keyed + ("glyphs" to JsonPrimitive("asset://here/fonts/{fontstack}/{range}.pbf")))
    }

    /** HERE's style by day or by night: the build's, else the one kept, else HERE's answer, kept without the key. */
    private suspend fun hereStyle(light: String): String = withContext(Dispatchers.IO) {
        val name = HERE_STYLE.format(light)
        runCatching { asset(name) }.getOrNull()?.let { return@withContext it }
        val file = kept?.resolve(name) ?: throw ServiceException(Failure.NotFound, "HERE")
        try {
            file.takeIf { it.isFile }?.readText()?.takeIf { it.trimStart().startsWith("{") }?.let { return@withContext it }
        } catch (e: IOException) {
            // Asked for again.
        }
        val style = http.text("HERE", Http.get("https://assets.vector.hereapi.com/styles/berlin/$light/mapbox/tilezen", mapOf("apikey" to keys.here)), keys.here)
        if (!style.trimStart().startsWith("{")) throw ServiceException(Failure.BadAnswer, "HERE")
        style.replace(keys.here, "{key}").also { text ->
            try {
                file.parentFile?.mkdirs()
                file.writeText(text)
            } catch (e: IOException) {
                // Drawn this once, and asked for again the next time.
            }
        }
    }

    private fun hereSatellite(): JsonElement {
        if (keys.here.isEmpty()) throw ServiceException(Failure.NoKey, "HERE")
        val tiles = "https://maps.hereapi.com/v3/base/mc/{z}/{x}/{y}/jpeg?style=explore.satellite.day&size=512&scale=2&lang=${language()}&apiKey=${keys.here}"
        return Http.JSON.parseToJsonElement(
            """{"version":8,"sources":{"here":{"type":"raster","tiles":["$tiles"],"tileSize":256,"maxzoom":19}},"layers":[{"id":"here","type":"raster","source":"here"}]}""",
        )
    }

    private suspend fun tomtom(view: MapView, dark: Boolean): JsonElement {
        val map = if (view == MapView.Satellite) "basic_street-satellite" else if (dark) "basic_street-dark" else "basic_street-light"
        val style = fetch("TomTom", "https://api.tomtom.com/maps/orbis/assets/styles/0.*/style.json", mapOf("apiVersion" to "1", "map" to map, "key" to keys.tomtom), keys.tomtom)
        // Its addresses come without the key.
        return rewrite(style) { url -> if (url.contains("api.tomtom.com/") && !url.contains("key=")) url + (if ('?' in url) "&" else "?") + "key=${keys.tomtom}" else url }
    }

    private suspend fun esri(view: MapView, dark: Boolean): JsonElement {
        val name = if (view == MapView.Satellite) "imagery" else if (dark) "navigation-night" else "navigation"
        val style = fetch("Esri", "https://basemapstyles-api.arcgis.com/arcgis/rest/services/styles/v2/styles/arcgis/$name", mapOf("language" to language(), "token" to keys.esri), keys.esri)
        // Its sources are ArcGIS services, which only answer ArcGIS software: they are named by their tiles instead.
        val sources = buildJsonObject {
            (style["sources"] as? JsonObject)?.forEach { (id, source) ->
                val o = source as? JsonObject ?: return@forEach
                val url = (o["url"] as? JsonPrimitive)?.content ?: ((o["tiles"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content.orEmpty()
                val root = url.substringBefore("/tile/").substringBefore('?').trimEnd('/')
                val vector = (o["type"] as? JsonPrimitive)?.content == "vector"
                put(id, buildJsonObject {
                    o.forEach { (k, v) -> if (k != "url" && k != "tiles") put(k, v) }
                    put("tiles", JsonArray(listOf(JsonPrimitive("$root/tile/{z}/{y}/{x}${if (vector) ".pbf" else ""}?token=${keys.esri}"))))
                    if ("maxzoom" !in o) put("maxzoom", JsonPrimitive(if (vector) 16 else 19))
                })
            }
        }
        return JsonObject(style + ("sources" to sources))
    }

    private fun rewrite(e: JsonElement, change: (String) -> String): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { (_, v) -> rewrite(v, change) })
        is JsonArray -> JsonArray(e.map { rewrite(it, change) })
        is JsonPrimitive -> if (e.isString && e.content.startsWith("https://")) JsonPrimitive(change(e.content)) else e
    }

    private companion object {
        /** Where the build keeps HERE's style, by day and by night. */
        const val HERE_STYLE = "here/berlin-%s.json"
    }
}
