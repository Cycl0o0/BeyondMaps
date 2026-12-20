package org.beyondmaps.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.beyondmaps.palette.Palettes
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import org.beyondmaps.palette.hex

/**
 * The phone's guidance, on a wrist, in the theme chosen on the phone: its signal for what to do, white for the road, on a
 * ground deeper than the phone's night. The watch has no day theme: its screen is lit only to be read.
 */
object Look {
    /**
     * The night of the theme the phone last named; the one the app starts with until it has. A screen that reads it is
     * drawn again when it changes.
     */
    var shades: Shades by mutableStateOf(Palettes.default.night)
        private set

    /** Takes the theme the phone names. One this version does not know is the one the app starts with. */
    fun wear(palette: String?) {
        shades = Palettes.of(palette).night
    }

    val White = Color(WHITE)

    /** The grounds over the map: the banner and the foot. */
    val Ground: Color get() = Color(shades.deep)
    val Fill: Color get() = Color(shades.fill)
    val Soft: Color get() = Color(shades.soft)

    /** What can be touched, and what is written on it. */
    val Action: Color get() = Color(shades.action)
    val OnAction: Color get() = Color(shades.onAction)

    /** What to do now, and what is written on it. */
    val Go: Color get() = Color(shades.go)
    val OnGo: Color get() = Color(shades.onGo)

    @OptIn(ExperimentalTextApi::class)
    private fun bricolage(opticalSize: Float) = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
            Font(
                R.font.bricolage_grotesque,
                weight = weight,
                variationSettings = FontVariation.Settings(
                    FontVariation.Setting("wght", weight.weight.toFloat()),
                    FontVariation.Setting("opsz", opticalSize),
                    FontVariation.Setting("wdth", 100f),
                ),
            )
        },
    )

    private val Text = bricolage(14f)
    private val Title = bricolage(24f)
    private val Display = bricolage(48f)

    /** The distance to the maneuver: the phone's Huge, at the size of a wrist. */
    val figure = TextStyle(fontFamily = Display, fontSize = 34.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = White, fontFeatureSettings = "tnum")
    val unit = TextStyle(fontFamily = Title, fontSize = 17.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = White)
    val title = TextStyle(fontFamily = Title, fontSize = 19.sp, lineHeight = 1.15.em, fontWeight = FontWeight.Bold, color = White)
    val road = TextStyle(fontFamily = Text, fontSize = 15.sp, lineHeight = 1.2.em, fontWeight = FontWeight.SemiBold, color = White)
    val foot = TextStyle(fontFamily = Text, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = White, fontFeatureSettings = "tnum")
    private val Small = TextStyle(fontFamily = Text, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    private val Label = TextStyle(fontFamily = Text, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
    val small: TextStyle get() = Small.copy(color = Soft)

    /** Written on [Go]. */
    val label: TextStyle get() = Label.copy(color = OnGo)

    /**
     * Mapbox Standard at night in the colors of [shades], as the phone draws it (StandardMap), without what a small screen
     * does not need: no buildings in 3D, no places, no plans inside buildings: the streets and the way.
     */
    fun style(shades: Shades): String {
        val look = shades.map
        val night = look.night ?: error("the watch wears the night of a theme")
        val config = listOf(
            "lightPreset" to "night", "show3dObjects" to false, "showTransitLabels" to true, "showPedestrianRoads" to true,
            "showIndoor" to false, "showPointOfInterestLabels" to false,
            "colorMotorways" to hex(look.motorways), "colorTrunks" to hex(look.trunks), "colorLand" to hex(look.land), "colorWater" to hex(look.water),
            "colorRoads" to hex(look.roads), "colorGreenspace" to hex(night.greenspace), "colorCommercial" to hex(night.commercial),
            "colorEducation" to hex(night.education), "colorMedical" to hex(night.medical), "colorIndustrial" to hex(night.industrial),
            "colorBuildings" to night.flat, "colorPlaceLabelSelect" to hex(look.chosen), "colorBuildingSelect" to hex(look.chosenBuilding),
        ).joinToString(",") { (k, v) -> "\"$k\":" + if (v is String) "\"$v\"" else "$v" }
        return """{"version":8,${light(night)}"imports":[{"id":"basemap","url":"mapbox://styles/mapbox/standard","config":{$config}}],"glyphs":"mapbox://fonts/mapbox/{fontstack}/{range}.pbf","sources":{},"layers":[]}"""
    }

    /**
     * The phone's light of the night: Standard's own is navy, and would turn land and water to one blue. Without the
     * shadows, which a flat map does not show and a watch would pay for.
     */
    private fun light(n: Shades.Night) = """"lights":[{"id":"ambient","type":"ambient","properties":{"color":"${hex(n.ambient)}","intensity":0.5}},
        {"id":"directional","type":"directional","properties":{"color":"${hex(n.sun)}","direction":[270,20],"intensity":["interpolate",["linear"],["zoom"],13,0,14,0.5],"cast-shadows":false}}],
        "fog":{"range":["interpolate",["linear"],["zoom"],13,["literal",[1,10]],15,["literal",[1,4]],22,["literal",[14,20]]],"vertical-range":[30,120],
        "color":"${hex(n.fog)}","high-color":"${hex(n.haze)}","space-color":"${hex(n.space)}","horizon-blend":0.02,"star-intensity":0.15},"""
}
