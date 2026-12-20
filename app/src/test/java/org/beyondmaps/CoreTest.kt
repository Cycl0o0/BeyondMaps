package org.beyondmaps

import org.beyondmaps.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs

class CoreTest {
    private val town = LatLon(46.1180, -0.4298)

    @Test
    fun coordinates() {
        assertEquals(town, LatLon.parse("46.1180,-0.4298"))
        assertEquals(town, LatLon.parse(" 46.1180N 0.4298W "))
        assertEquals(town, LatLon.parse("46.1180, -0.4298"))
        for (bad in listOf("95,0", "46.1", "a,b", "-46S,1", "12 rue de la Paix", "")) assertNull(bad, LatLon.parse(bad))
        assertEquals("46°07'04.8\"N 0°25'47.3\"W", town.dms())
        assertEquals("46.118000,-0.429800", town.latLon())
        assertEquals("-0.429800,46.118000", town.lonLat())
    }

    @Test
    fun distancesMatchGeographicLib() {
        val paris = LatLon(48.853, 2.3499)
        assertEquals(369_200.0, Geodesy.distance(paris, town), 1_500.0)
        assertEquals(0.0, Geodesy.distance(paris, paris), 0.0)
        val far = Geodesy.destination(town, 60.0, 5_000.0)
        assertEquals(5_000.0, Geodesy.distance(town, far), 15.0)
        assertEquals(60.0, Geodesy.bearing(town, far), 0.2)
        assertEquals(5_000.0, Geodesy.quick(town, far), 15.0)
        val box = Geodesy.boundsAround(town, 1_000.0)
        for (b in 0 until 360 step 15) assertTrue(Geodesy.destination(town, b.toDouble(), 999.0) in box)
    }

    @Test
    fun flexiblePolyline() {
        val expected = listOf(LatLon(50.10228, 8.69821), LatLon(50.10201, 8.69567), LatLon(50.10063, 8.69150), LatLon(50.09878, 8.68752))
        for (text in listOf("BFoz5xJ67i1B1B7PzIhaxL7Y", "BlBoz5xJ67i1BU1B7PUzIhaUxL7YU")) {
            val points = Polyline.decodeFlexible(text)
            assertEquals(4, points.size)
            points.zip(expected).forEach { (a, b) -> assertTrue(abs(a.lat - b.lat) < 1e-5 && abs(a.lon - b.lon) < 1e-5) }
        }
        for (bad in listOf("", "CFoz5xJ67i1B", "BFoz5xJ*", "BFoz5xJ", "BF_____________")) assertThrows(bad, IllegalArgumentException::class.java) { Polyline.decodeFlexible(bad) }
        assertEquals(emptyList<LatLon>(), Polyline.decodeFlexible("BF"))
    }

    @Test
    fun googlePolyline() {
        val points = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        assertEquals(listOf(LatLon(38.5, -120.2), LatLon(40.7, -120.95), LatLon(43.252, -126.453)), points)
        assertEquals(1, Polyline.decode("_p~iF~ps|U_ulL", 5).size)
    }

    @Test
    fun signsInCapitals() {
        assertEquals("Sainte-Lune Eclipses", "SAINTE-LUNE ECLIPSES".calm())
        assertEquals("Eclipses St Elme - QUAI", "ECLIPSES St Elme - QUAI".calm())
        assertEquals("Gare SNCF", "GARE SNCF".calm())
        assertEquals("CHU Solstice", "CHU SOLSTICE".calm())
        assertEquals("St Elme Capitainerie", "ST ELME CAPITAINERIE".calm())
        assertEquals("Gare de la Ville", "GARE DE LA VILLE".calm())
        for (same in listOf("Gare de Sainte-Lune", "ZI", "Les Pyrénées", "TGV", "McGuffin's")) assertEquals(same, same.calm())
    }

    @Test
    fun values() {
        val fr = Format(Units.Metric, Locale.FRANCE)
        assertEquals("850\u00A0m", fr.distance(852.0).toString())
        assertEquals("1,2\u00A0km", fr.distance(1_230.0).toString())
        assertEquals("1,0\u00A0km", fr.distance(996.0).toString())
        assertEquals("12\u00A0km", fr.distance(12_300.0).toString())
        assertEquals("350\u00A0m", fr.approach(338.0).toString())
        assertEquals("80\u00A0m", fr.approach(83.0).toString())
        assertEquals("3.4\u00A0mi", Format(Units.Imperial, Locale.US).distance(5_500.0).toString())
        assertEquals("50", fr.limit(50.0))
        assertEquals("1\u00A0min", Format.duration(12.0))
        assertEquals("1\u00A0h\u00A005", Format.duration(3_900.0))
        assertEquals("59\u00A0min", Format.duration(3_560.0))
    }

    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 12, 13 + day, hour, minute, 0, 0, ZoneId.of("Europe/Paris"))

    @Test
    fun openingHours() {
        fun t(day: Int, h: Int, m: Int = 0) = DayTime(day, h * 60 + m)
        // 14 December 2026 is a Monday (day 1).
        val hours = OpeningHours(listOf(
            Period(t(1, 12), t(1, 14, 30)), Period(t(1, 19), t(1, 22, 30)),
            Period(t(5, 12), t(6, 2)),
            Period(t(6, 22), DayTime(6, DayTime.DAY)), Period(t(7, 0), t(7, 3)),
        ))
        assertEquals(1, at(1, 0).dayOfWeek.value)
        assertEquals(OpenStatus.Open(t(1, 14, 30), 90), hours.status(at(1, 13)))
        assertEquals(OpenStatus.Closed(t(1, 19), 0), hours.status(at(1, 15)))
        assertEquals(OpenStatus.Closed(t(5, 12), 4), hours.status(at(1, 23)))
        // Past midnight, the evening before still holds.
        assertEquals(OpenStatus.Open(t(6, 2), 60), hours.status(at(6, 1)))
        // Two periods that touch at midnight are one opening.
        assertEquals(OpenStatus.Open(t(7, 3), 240), hours.status(at(6, 23)))
        assertEquals(OpenStatus.Closed(t(1, 12), 1), hours.status(at(7, 12)))
        assertEquals(OpenStatus.Always, OpeningHours.ALWAYS.status(at(3, 4)))
        val everyDay = OpeningHours((1..7).map { Period(DayTime(it, 0), DayTime(it % 7 + 1, 0)) })
        assertEquals(OpenStatus.Always, everyDay.status(at(3, 4)))
        assertEquals(listOf("12:00–14:30", "19:00–22:30"), hours.ranges(java.time.DayOfWeek.MONDAY))
    }

    @Test
    fun links() {
        fun target(text: String) = Links.parse(text)
        assertEquals(LinkTarget(town), target("geo:46.1180,-0.4298"))
        assertEquals(17.0, target("geo:46.1180,-0.4298,12;u=35?z=17")?.zoom)
        assertEquals(LinkTarget(LatLon(46.1185, -0.4290), query = "Place des Éclipses"), target("geo:0,0?q=46.1185,-0.4290(Place%20des%20%C3%89clipses)"))
        assertEquals(LinkTarget(query = "Halle aux Comètes, Sainte-Lune"), target("geo:0,0?q=Halle+aux+Com%C3%A8tes,+Sainte-Lune"))
        assertNull(target("geo:95,0"))
        assertNull(target("geo:"))
        assertEquals(LinkTarget(town, 15.0), target("https://www.google.com/maps/@46.1180,-0.4298,15z"))
        val place = target("https://www.google.com/maps/place/Place+des+%C3%89clipses,+96100+Sainte-Lune/@46.1181,-0.4300,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d46.1179912!4d-0.4298388!16s")
        assertEquals(LatLon(46.1179912, -0.4298388), place?.position)
        assertEquals("Place des Éclipses, 96100 Sainte-Lune", place?.query)
        assertEquals(town, target("https://maps.google.com/?q=46.1180,-0.4298")?.position)
        assertEquals("Halle aux Comètes", target("https://www.google.com/maps/search/?api=1&query=Halle%20aux%20Com%C3%A8tes")?.query)
        val way = target("https://www.google.com/maps/dir/?api=1&origin=Sainte-Lune&destination=46.12,-0.43&travelmode=transit")
        assertEquals(LinkTarget(LatLon(46.12, -0.43), directions = true, mode = TravelMode.Transit, from = "Sainte-Lune"), way)
        assertEquals(LinkTarget(directions = true, from = "Halle aux Comètes", query = "Place des Éclipses"), target("https://www.google.fr/maps/dir/Halle+aux+Com%C3%A8tes/Place+des+%C3%89clipses/@46.12,-0.43,15z/data=!3m1"))
        assertEquals(LinkTarget(LatLon(46.12, -0.43), directions = true, mode = TravelMode.Walk), target("google.navigation:q=46.12,-0.43&mode=w"))
        assertTrue(Links.isShort("https://maps.app.goo.gl/AbCdEf123"))
        assertFalse(Links.isShort("https://www.google.com/maps/@1,2,3z"))
        assertEquals(LinkTarget(town, 14.0, "Sainte-Lune"), target("https://maps.apple.com/?ll=46.1180,-0.4298&q=Sainte-Lune&z=14"))
        assertEquals("Place des Éclipses, Sainte-Lune", target("https://maps.apple.com/?address=Place%20des%20%C3%89clipses,%20Sainte-Lune")?.query)
        assertEquals(LinkTarget(LatLon(46.12, -0.43), query = "Zodiaque"), target("https://maps.apple.com/place?coordinate=46.12,-0.43&name=Zodiaque"))
        assertEquals(LinkTarget(town, 16.0), target("https://www.openstreetmap.org/#map=16/46.1180/-0.4298"))
        assertEquals(LinkTarget(LatLon(46.12, -0.43), 12.0), target("https://www.openstreetmap.org/?mlat=46.12&mlon=-0.43#map=12/46.1/-0.4"))
        assertNull(target("https://example.com/?q=46.12,-0.43"))
        assertNull(target("not a link"))
        for (style in Links.Style.entries) assertEquals(LatLon(46.118012, -0.4298), target(Links.write(style, LatLon(46.1180123, -0.4298), "Café du Quai"))?.position)
        assertEquals("https://maps.app.goo.gl/x1", Links.find("Place des Éclipses\nhttps://maps.app.goo.gl/x1"))
    }

    @Test
    fun files() {
        val points = listOf(Waypoint("Café & <Cie>", town, 1_700_000_000), Waypoint("Gare", LatLon(46.1290, -0.4240), 5))
        assertEquals(points, Exchange.read(Exchange.writeJson(points)))
        assertEquals(points.map { it.copy(created = null) }, Exchange.read(Exchange.writeGpx(points)))
        assertEquals(points.map { it.copy(created = null) }, Exchange.read(Exchange.writeGeoJson(points)))
        assertThrows(IllegalArgumentException::class.java) { Exchange.read("<!DOCTYPE x [<!ENTITY a \"b\">]><gpx/>") }
        assertThrows(IllegalArgumentException::class.java) { Exchange.read("hello") }
    }

    private object Words : GuideWords {
        override fun inDistance(meters: Double, instruction: String) = "In ${meters.toInt()}: $instruction"
        override fun getOffSoon(stop: String) = "Get off at $stop"
        override val arrived = "Arrived"
    }

    /** North 1 km, then east 1 km. */
    private fun corner(mode: TravelMode = TravelMode.Drive): Route {
        val start = LatLon(46.10, -0.45)
        val turn = Geodesy.destination(start, 0.0, 1_000.0)
        val end = Geodesy.destination(turn, 90.0, 1_000.0)
        return Route(
            mode, Router.Valhalla, 2_000.0, 200.0, "", listOf(start, turn, end),
            listOf(
                Step("Go north", Maneuver("depart"), 1_000.0, 100.0, start),
                Step("Turn right", Maneuver("turn", "right"), 1_000.0, 100.0, turn),
                Step("Arrive", Maneuver("arrive"), 0.0, 0.0, end),
            ),
        )
    }

    @Test
    fun guidance() {
        val route = corner()
        val guide = Guide(route, Words)
        assertEquals(2_000.0, guide.totalM, 5.0)
        val (start, turn) = route.geometry
        val said = ArrayList<String>()
        fun go(p: LatLon): Progress {
            val (progress, events) = guide.update(p, 5.0)
            events.forEach { said += if (it is GuideEvent.Say) it.text else it.toString() }
            return progress
        }
        val first = go(Geodesy.destination(start, 0.0, 10.0))
        assertEquals(0, first.step)
        assertEquals(990.0, first.toNextM, 5.0)
        assertEquals(0.0, (first.bearing + 180) % 360 - 180, 0.5)
        go(Geodesy.destination(start, 0.0, 720.0))
        val near = go(Geodesy.destination(start, 0.0, 970.0))
        assertEquals(1_030.0, near.remainingM, 6.0)
        assertEquals(103.0, near.remainingS, 1.0)
        val after = go(Geodesy.destination(turn, 90.0, 100.0))
        assertEquals(1, after.step)
        assertEquals(90.0, after.bearing, 0.5)
        // Away from the road: three positions in a row, then back.
        repeat(2) { assertFalse(go(Geodesy.destination(turn, 45.0, 400.0)).offRoute) }
        assertTrue(go(Geodesy.destination(turn, 45.0, 400.0)).offRoute)
        assertFalse(go(Geodesy.destination(turn, 90.0, 500.0)).offRoute)
        go(Geodesy.destination(turn, 90.0, 985.0))
        assertEquals(listOf("Go north", "In 300: Turn right", "Turn right", "OffRoute", "Arrive", "Arrived", "Arrived"), said)
    }
}
