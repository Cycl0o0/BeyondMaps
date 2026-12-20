package org.beyondmaps.core

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/** What a map link points at: a position, a text to search for, or both; and whether it asks for the way there. */
data class LinkTarget(
    val position: LatLon? = null,
    val zoom: Double? = null,
    /** A name for the position, or what to search for when there is none. */
    val query: String? = null,
    val directions: Boolean = false,
    val mode: TravelMode? = null,
    /** Where the way starts, when the link says so. */
    val from: String? = null,
)

/** The links other map apps share: `geo:`, Google Maps, Apple Maps and OpenStreetMap read and written; Waze, HERE WeGo and Plus Codes read. */
object Links {
    enum class Style(val label: String) { Google("Google Maps"), Apple("Apple Maps"), OpenStreetMap("OpenStreetMap"), Geo("geo:") }

    fun write(style: Style, at: LatLon, name: String?, zoom: Double = 17.0): String {
        val lat = trim(at.lat)
        val lon = trim(at.lon)
        val z = zoom.roundToInt().coerceIn(1, 19)
        return when (style) {
            Style.Google -> "https://www.google.com/maps/search/?api=1&query=$lat%2C$lon"
            Style.Apple -> "https://maps.apple.com/?ll=$lat,$lon" + (name?.let { "&q=${encode(it)}" } ?: "") + "&z=$z"
            Style.OpenStreetMap -> "https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=$z/$lat/$lon"
            Style.Geo -> "geo:$lat,$lon?q=$lat,$lon" + (name?.let { "(${encode(it)})" } ?: "")
        }
    }

    /** Short links, which have to be opened once to know where they lead. */
    fun isShort(text: String): Boolean {
        val url = Url.parse(text) ?: return false
        return url.host == "maps.app.goo.gl" || url.host == "maps.apple" || (url.host == "goo.gl" && url.path.startsWith("/maps"))
    }

    /** The first link in a shared text, which often comes with the name of the place above it. */
    fun find(text: String): String? = Regex("(?:https?://|geo:|google\\.navigation:)\\S+").find(text)?.value

    fun parse(text: String): LinkTarget? {
        val t = text.trim()
        val lower = t.lowercase(Locale.ROOT)
        if (lower.startsWith("geo:")) return geo(t.substring(4))
        if (lower.startsWith("google.navigation:")) return navigation(t.substring("google.navigation:".length))
        val url = Url.parse(t) ?: return null
        val host = url.host.removePrefix("www.")
        val target = when {
            host == "maps.apple.com" || host == "maps.apple" -> apple(url)
            host == "openstreetmap.org" || host == "osm.org" -> osm(url)
            host == "waze.com" || host == "ul.waze.com" -> waze(url)
            host == "wego.here.com" || host == "share.here.com" -> here(url)
            host == "plus.codes" -> Grids.fromPlusCode(url.path.trim('/'))?.let { LinkTarget(it) }
            host.startsWith("maps.google.") || (host.startsWith("google.") && url.path.startsWith("/maps")) -> google(url)
            else -> null
        } ?: return null
        return target.takeIf { it.position != null || it.query != null }
    }

    private class Url(val host: String, val path: String, val query: List<Pair<String, String>>, val fragment: String, val full: String) {
        operator fun get(name: String): String? = query.firstOrNull { it.first == name }?.second?.trim()?.ifEmpty { null }

        companion object {
            fun parse(text: String): Url? {
                val match = Regex("^https?://([^/?#]+)([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$", RegexOption.IGNORE_CASE).find(text.trim()) ?: return null
                val (host, path, query, fragment) = match.destructured
                return Url(host.lowercase(Locale.ROOT).substringBefore(':'), path, pairs(query), fragment, text.trim())
            }
        }
    }

    private fun pairs(query: String): List<Pair<String, String>> = query.split('&').filter { it.isNotEmpty() }
        .map { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }

    private fun decode(text: String): String = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun trim(v: Double): String = String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.')

    /** Coordinates, with or without a label (`lat,lon(Label)`), else a text to search for. */
    private fun LinkTarget.with(value: String): LinkTarget {
        val at = LatLon.parse(value.substringBefore('('))
        val label = value.substringAfter('(', "").trimEnd(')').clean()
        return if (at != null) copy(position = at, query = label ?: query) else copy(query = value.clean() ?: query)
    }

    private fun geo(rest: String): LinkTarget? {
        val coordinates = rest.substringBefore('?').substringBefore(';').split(',')
        var target = LinkTarget(position = LatLon.of(coordinates.getOrNull(0)?.trim()?.toDoubleOrNull(), coordinates.getOrNull(1)?.trim()?.toDoubleOrNull()))
        for ((key, value) in pairs(rest.substringAfter('?', ""))) {
            when (key) {
                "z" -> target = target.copy(zoom = value.toDoubleOrNull())
                "q" -> if (value.isNotBlank()) {
                    // `0,0` with a query means that there is no position.
                    if (target.position == LatLon(0.0, 0.0)) target = target.copy(position = null)
                    target = target.with(value)
                }
            }
        }
        return target.takeIf { it.position != null || it.query != null }
    }

    /** `google.navigation:q=…&mode=d`: what apps send to start the way somewhere. */
    private fun navigation(rest: String): LinkTarget? {
        val query = pairs(rest.removePrefix("//").removePrefix("?"))
        val to = query.firstOrNull { it.first == "q" }?.second ?: query.firstOrNull { it.first == "ll" }?.second ?: return null
        return LinkTarget(directions = true, mode = mode(query.firstOrNull { it.first == "mode" }?.second)).with(to)
    }

    private fun mode(text: String?): TravelMode? = when (text?.lowercase(Locale.ROOT)) {
        "d", "driving", "car" -> TravelMode.Drive
        "w", "walking", "walk" -> TravelMode.Walk
        "b", "bicycling", "cycling", "c" -> TravelMode.Cycle
        "r", "transit" -> TravelMode.Transit
        else -> null
    }

    private fun google(url: Url): LinkTarget {
        var target = LinkTarget()
        val segments = url.path.split('/')
        // The view (`@lat,lon,15z`), then the place itself (`!3dLAT!4dLON`), which wins.
        segments.firstOrNull { it.startsWith("@") }?.drop(1)?.split(',')?.let { at ->
            target = target.copy(
                position = LatLon.of(at.getOrNull(0)?.toDoubleOrNull(), at.getOrNull(1)?.toDoubleOrNull()),
                zoom = at.getOrNull(2)?.takeIf { it.endsWith("z") }?.dropLast(1)?.toDoubleOrNull(),
            )
        }
        val lat = Regex("!3d(-?[0-9.]+)").findAll(url.full).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()
        val lon = Regex("!4d(-?[0-9.]+)").findAll(url.full).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()
        LatLon.of(lat, lon)?.let { target = target.copy(position = it) }
        val place = segments.indexOf("place").takeIf { it >= 0 }?.let { segments.getOrNull(it + 1) }?.takeIf { it.isNotEmpty() && !it.startsWith("@") }?.let(::decode)
        if (place != null) target = if (target.position == null) target.with(place) else if (LatLon.parse(place) == null) target.copy(query = place.clean()) else target
        val dir = segments.indexOf("dir")
        if (dir >= 0) {
            val stops = segments.drop(dir + 1).takeWhile { !it.startsWith("@") && !it.startsWith("data=") }.map(::decode).filter { it.isNotBlank() }
            val to = url["destination"] ?: stops.lastOrNull()
            target = LinkTarget(directions = true, mode = mode(url["travelmode"]), from = url["origin"] ?: stops.dropLast(1).firstOrNull())
            if (to != null) target = target.with(to)
            return target
        }
        for (name in listOf("query", "q", "daddr", "destination", "ll")) {
            if (target.position != null) break
            url[name]?.let { target = target.with(it).copy(directions = name == "daddr") }
        }
        return target
    }

    private fun apple(url: Url): LinkTarget {
        var target = LinkTarget(zoom = url["z"]?.toDoubleOrNull())
        (url["daddr"] ?: url["destination"])?.let {
            return target.copy(directions = true, mode = mode(url["dirflg"] ?: url["mode"]), from = url["saddr"] ?: url["source"]).with(it)
        }
        for (name in listOf("coordinate", "ll", "sll", "center")) {
            url[name]?.let(LatLon::parse)?.let { target = target.copy(position = it) }
            if (target.position != null) break
        }
        for (name in listOf("q", "name", "address")) {
            val value = url[name] ?: continue
            target = if (target.position != null) target.copy(query = value.clean()) else target.with(value)
            break
        }
        return target
    }

    /** `waze.com/ul?ll=…&navigate=yes` */
    private fun waze(url: Url): LinkTarget {
        val to = url["ll"] ?: url["latlng"] ?: url["to"]?.removePrefix("ll.") ?: url["q"] ?: return LinkTarget()
        return LinkTarget(query = url["q"].takeIf { url["ll"] != null }, directions = url["navigate"] == "yes" || url["to"] != null, mode = TravelMode.Drive.takeIf { url["navigate"] == "yes" }).with(to)
    }

    /** `share.here.com/l/lat,lon,Name`, `wego.here.com/directions/mix/From:lat,lon/To:lat,lon`, `?map=lat,lon,zoom`. */
    private fun here(url: Url): LinkTarget {
        fun point(text: String): LinkTarget? {
            val parts = text.substringAfterLast(':').split(',')
            val at = LatLon.of(parts.getOrNull(0)?.trim()?.toDoubleOrNull(), parts.getOrNull(1)?.trim()?.toDoubleOrNull()) ?: return null
            return LinkTarget(at, query = parts.getOrNull(2)?.let(::decode).clean() ?: text.substringBeforeLast(':', "").let(::decode).clean())
        }
        val segments = url.path.split('/').filter { it.isNotEmpty() }
        val way = segments.firstOrNull() == "directions" || segments.firstOrNull() == "r"
        segments.lastOrNull()?.let(::point)?.let { return it.copy(directions = way) }
        val view = url["map"]?.split(',') ?: return LinkTarget()
        return LinkTarget(LatLon.of(view.getOrNull(0)?.toDoubleOrNull(), view.getOrNull(1)?.toDoubleOrNull()), view.getOrNull(2)?.toDoubleOrNull())
    }

    private fun osm(url: Url): LinkTarget {
        var target = LinkTarget()
        url["route"]?.split(';')?.lastOrNull()?.let(LatLon::parse)?.let { return LinkTarget(it, directions = true) }
        url.fragment.split('&').firstOrNull { it.startsWith("map=") }?.drop(4)?.split('/')?.map { it.toDoubleOrNull() }?.let { view ->
            target = LinkTarget(LatLon.of(view.getOrNull(1), view.getOrNull(2)), view.getOrNull(0))
        }
        // A marker is the point itself.
        LatLon.of(url["mlat"]?.toDoubleOrNull(), url["mlon"]?.toDoubleOrNull())?.let { target = target.copy(position = it) }
        if (target.position == null) url["query"]?.let { target = target.with(it) }
        return target
    }
}
