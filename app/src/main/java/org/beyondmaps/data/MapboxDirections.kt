package org.beyondmaps.data

import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.Congestion
import org.beyondmaps.core.Incident
import org.beyondmaps.core.Lane
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Maneuver
import org.beyondmaps.core.Polyline
import org.beyondmaps.core.Prompt
import org.beyondmaps.core.RawDirections
import org.beyondmaps.core.Route
import org.beyondmaps.core.Router
import org.beyondmaps.core.Step
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.spans
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Mapbox Directions v5: the routes the app drives with, with traffic, lanes, limits and spoken instructions. */
class MapboxDirections(private val http: Http, private val quota: Quota, private val token: String) {
    val available get() = token.isNotEmpty()

    suspend fun routes(request: RouteRequest): List<Route> {
        if (!available) throw ServiceException(Failure.NoKey, MapboxPlaces.NAME)
        // Only the profile without live traffic can work back from a time of arrival.
        val driving = request.mode == TravelMode.Drive
        val arriveBy = request.timing is Timing.ArriveBy
        val profile = when (request.mode) {
            TravelMode.Drive -> if (arriveBy) "driving" else "driving-traffic"
            TravelMode.Walk -> "walking"
            TravelMode.Cycle -> "cycling"
            TravelMode.Transit -> throw ServiceException(Failure.BadRequest, MapboxPlaces.NAME)
        }
        quota.spend(Product.MapboxDirections)
        val exclude = request.avoid.mapNotNull {
            when {
                it == Avoid.Ferries -> "ferry"
                !driving -> null
                it == Avoid.Tolls -> "toll"
                else -> "motorway"
            }
        }
        val http1 = Http.get(
            "${MapboxPlaces.BASE}/directions/v5/mapbox/$profile/" + request.stops.joinToString(";") { it.lonLat() },
            mapOf(
                "alternatives" to "${request.alternatives && request.stops.size == 2}",
                "geometries" to "polyline6",
                "overview" to "full",
                "steps" to "true",
                "banner_instructions" to "true",
                "voice_instructions" to "true",
                "roundabout_exits" to "true",
                "voice_units" to if (request.imperial) "imperial" else "metric",
                "language" to request.language,
                "annotations" to when {
                    profile == "driving-traffic" -> "congestion_numeric,maxspeed,closure,duration,distance"
                    driving -> "maxspeed,duration,distance"
                    else -> "duration,distance"
                },
                "enable_refresh" to if (profile == "driving-traffic") "true" else null,
                "exclude" to exclude.joinToString(",").ifEmpty { null },
                "depart_at" to (request.timing as? Timing.DepartAt)?.takeIf { driving }?.at?.atOffset(ZoneOffset.UTC)?.format(MINUTE),
                "arrive_by" to (request.timing as? Timing.ArriveBy)?.takeIf { driving }?.at?.atOffset(ZoneOffset.UTC)?.format(MINUTE),
                "bearings" to request.bearing?.let { "${((it % 360 + 360) % 360).toInt()},60" + ";".repeat(request.stops.size - 1) },
                "access_token" to token,
            ),
        )
        val text = http.text(MapboxPlaces.NAME, http1, token)
        return parse(text, http1.url.toString(), request.mode)
    }

    companion object {
        private val MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm'Z'", Locale.ROOT)

        internal fun parse(text: String, url: String, mode: TravelMode): List<Route> {
            val answer = runCatching { Http.JSON.parseToJsonElement(text) }.getOrNull() ?: throw ServiceException(Failure.BadAnswer, MapboxPlaces.NAME)
            when (val code = answer["code"].str) {
                "Ok" -> Unit
                "NoRoute", "NoSegment" -> throw ServiceException(Failure.NotFound, MapboxPlaces.NAME, code)
                else -> throw ServiceException(Failure.BadRequest, MapboxPlaces.NAME, answer["message"].str ?: code)
            }
            return answer["routes"].list.mapIndexedNotNull { i, r -> route(r, mode, RawDirections(text, url, i)) }
                .ifEmpty { throw ServiceException(Failure.NotFound, MapboxPlaces.NAME) }
        }

        private fun route(r: JsonElement, mode: TravelMode, raw: RawDirections): Route? {
            val line = r["geometry"].let { g -> g.str?.let { Polyline.decode(it, 6) } ?: g["coordinates"].list.mapNotNull { it.lonLat } }
            if (line.size < 2) return null
            val legs = r["legs"].list
            val steps = ArrayList<Step>()
            for ((legIndex, leg) in legs.withIndex()) {
                val raws = leg["steps"].list
                raws.forEachIndexed { i, s ->
                    val maneuver = s["maneuver"]
                    val at = maneuver["location"].lonLat ?: return@forEachIndexed
                    // The banner about this maneuver is shown while travelling the step before it.
                    val banners = raws.getOrNull(i - 1)["bannerInstructions"].list
                    val banner = banners.lastOrNull()
                    steps += Step(
                        instruction = maneuver["instruction"].str.orEmpty(),
                        maneuver = Maneuver(
                            type = maneuver["type"].str ?: "continue",
                            modifier = maneuver["modifier"].str,
                            exit = maneuver["exit"].int,
                        ),
                        distanceM = s["distance"].num ?: 0.0,
                        durationS = s["duration"].num ?: 0.0,
                        at = at,
                        road = banner["primary"]["text"].str ?: listOfNotNull(s["ref"].str, s["name"].str).joinToString(" ").ifEmpty { null },
                        sign = banner["secondary"]["text"].str ?: s["destinations"].str?.substringAfter(": ")?.split(", ")?.take(2)?.joinToString(", "),
                        bearingAfter = maneuver["bearing_after"].num,
                        travel = s["mode"].str,
                        prompts = s["voiceInstructions"].list.mapNotNull { v ->
                            Prompt(v["distanceAlongGeometry"].num ?: return@mapNotNull null, v["announcement"].str ?: return@mapNotNull null)
                        },
                        lanes = lanes(banners, s),
                    )
                }
                // The arrival at a stop on the way is followed by a departure from it.
                if (legIndex < legs.lastIndex && steps.lastOrNull()?.maneuver?.type == "arrive") steps[steps.lastIndex] = steps.last().copy(maneuver = Maneuver("arrive", "stop"))
            }
            val annotations = legs.map { it["annotation"] }
            val congestion = annotations.flatMap { it["congestion_numeric"].list }.map { level(it.num) }
            val limits = annotations.flatMap { it["maxspeed"].list }.map { m -> m["speed"].num?.let { if (m["unit"].str == "mph") it * 1.609344 else it } }
            val intersections = legs.flatMap { it["steps"].list }.flatMap { it["intersections"].list }
            // Positions of incidents are counted from the start of their leg.
            var offset = 0
            val incidents = legs.flatMap { leg ->
                val start = offset
                offset += leg["annotation"]["distance"].list.size
                leg["incidents"].list.mapNotNull { incident(it, line, start) }
            }
            return Route(
                mode = mode,
                router = Router.Mapbox,
                distanceM = r["distance"].num ?: return null,
                durationS = r["duration"].num ?: return null,
                typicalS = r["duration_typical"].num,
                summary = legs.mapNotNull { it["summary"].str }.joinToString(" / "),
                geometry = line,
                steps = steps,
                congestion = if (congestion.size == line.size - 1) spans(congestion) else emptyList(),
                limits = if (limits.size == line.size - 1) spans(limits).mapNotNull { s -> s.value?.let { org.beyondmaps.core.Span(s.from, s.to, it) } } else emptyList(),
                hasToll = intersections.any { i -> i["toll_collection"] != null || i["classes"].list.any { it.str == "toll" } },
                hasFerry = steps.any { it.travel == "ferry" },
                incidents = incidents,
                raw = raw,
            )
        }

        private fun lanes(banners: List<JsonElement>, step: JsonElement): List<Lane> {
            val drawn = banners.lastOrNull { b -> b["sub"]["components"].list.any { it["type"].str == "lane" } }
            if (drawn != null) {
                return drawn["sub"]["components"].list.filter { it["type"].str == "lane" }.map { c ->
                    val directions = c["directions"].list.mapNotNull { it.str }
                    Lane(directions, if (c["active"].bool) c["active_direction"].str ?: directions.firstOrNull() else null)
                }
            }
            val lanes = step["intersections"][0]["lanes"].list
            // Lanes that all lead the same way say nothing.
            if (lanes.size < 2 || lanes.all { it["valid"].bool }) return emptyList()
            return lanes.map { l -> Lane(l["indications"].list.mapNotNull { it.str }, if (l["valid"].bool) l["valid_indication"].str else null) }
        }

        private fun level(numeric: Double?): Congestion = when {
            numeric == null -> Congestion.Unknown
            numeric < 40 -> Congestion.Low
            numeric < 60 -> Congestion.Moderate
            numeric < 80 -> Congestion.Heavy
            else -> Congestion.Severe
        }

        private fun incident(i: JsonElement, line: List<LatLon>, offset: Int): Incident? {
            val from = offset + (i["geometry_index_start"].int ?: return null)
            val to = offset + (i["geometry_index_end"].int ?: return null)
            val at = line.getOrNull(from) ?: return null
            return Incident(
                at = at,
                kind = i["type"].str ?: "miscellaneous",
                text = i["description"].str ?: i["long_description"].str ?: "",
                line = line.subList(from, (to + 1).coerceIn(from + 1, line.size)),
                road = i["affected_road_names"][0].str,
                until = instant(i["end_time"].str),
            )
        }
    }
}
