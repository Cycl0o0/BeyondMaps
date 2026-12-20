package org.beyondmaps.map

import com.mapbox.maps.Style
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.hex
import org.beyondmaps.data.MapView as View

/** Mapbox Standard in the colors of the theme, for the map and for the pictures of it. */
object StandardMap {
    /** The settings of Mapbox Standard for a scene. */
    fun settings(s: Scene): Map<String, Any> = buildMap {
        put("lightPreset", if (s.dark) "night" else "day")
        put("show3dObjects", s.buildings)
        put("showTransitLabels", true)
        put("showPedestrianRoads", s.view != View.Drive)
        // Its plans inside buildings, where it has some: airports, some stations.
        put("showIndoor", s.view != View.Drive)
        // Quiet on the way somewhere, talkative when looking around.
        put("densityPointOfInterestLabels", when (s.view) { View.Drive -> 1.0; View.Transit -> 2.0; else -> 4.0 })
        if (s.view != View.Satellite) {
            val look = s.shades.map
            put("colorMotorways", hex(look.motorways))
            put("colorTrunks", hex(look.trunks))
            // The light of NIGHT leaves about half of the night's colors.
            put("colorLand", hex(look.land))
            put("colorWater", hex(look.water))
            put("colorRoads", hex(look.roads))
            look.night?.let { night ->
                put("colorGreenspace", hex(night.greenspace))
                put("colorCommercial", hex(night.commercial))
                put("colorEducation", hex(night.education))
                put("colorMedical", hex(night.medical))
                put("colorIndustrial", hex(night.industrial))
                put("colorBuildings", if (s.buildings) hex(night.buildings) else night.flat)
            }
            put("colorPlaceLabelSelect", hex(look.chosen))
            put("colorBuildingSelect", hex(look.chosenBuilding))
        }
    }

    /** The whole style, already set for the scene: loaded plain, it would flash its day colors at night. */
    fun json(s: Scene): String {
        val config = settings(s).entries.joinToString(",") { (k, v) -> "\"$k\":" + if (v is String) "\"$v\"" else "$v" }
        val satellite = s.view == View.Satellite
        val url = if (satellite) Style.STANDARD_SATELLITE else Style.STANDARD
        val night = s.shades.map.night?.takeIf { !satellite }?.let(::night).orEmpty()
        return """{"version":8,$night"imports":[{"id":"basemap","url":"$url","config":{$config}}],"glyphs":"mapbox://fonts/mapbox/{fontstack}/{range}.pbf","sources":{},"layers":[]}"""
    }

    /** The light and the far haze of the night. Those of Standard are navy blue, and turn any ground to it: waters and land look the same. */
    private fun night(n: Shades.Night) = """"lights":[{"id":"ambient","type":"ambient","properties":{"color":"${hex(n.ambient)}","intensity":0.5}},
        {"id":"directional","type":"directional","properties":{"color":"${hex(n.sun)}","direction":[270,20],"intensity":["interpolate",["linear"],["zoom"],13,0,14,0.5],"cast-shadows":true,"shadow-intensity":0.5}}],
        "fog":{"range":["interpolate",["linear"],["zoom"],13,["literal",[1,10]],15,["literal",[1,4]],22,["literal",[14,20]]],"vertical-range":[30,120],
        "color":"${hex(n.fog)}","high-color":"${hex(n.haze)}","space-color":"${hex(n.space)}","horizon-blend":0.02,"star-intensity":0.15},"""
}
