package org.beyondmaps

import org.beyondmaps.core.*
import org.beyondmaps.data.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** What is told of a point: the church square of Sainte-Lune, a town that does not exist (testdata/README.md). */
class PointTest {
    private val point = LatLon(46.11799, -0.42984)

    @Test
    fun grids() {
        val (e, n) = Mercator.meters(point)
        assertEquals(-47_849.6, e, 0.1)
        assertEquals(5_799_277.4, n, 0.1)
        assertEquals("16/32689/23284", Mercator.tile(point, 16).toString())
        assertEquals(1.66, Mercator.metersPerPixel(point.lat, 16.0), 0.01)
        val (x, y) = Mercator.world(point)
        assertTrue(Geodesy.quick(point, Mercator.point(x, y)) < 0.001)

        val eiffel = Grids.utm(LatLon(48.8582, 2.2945))!!
        assertEquals("31U", eiffel.zone)
        assertEquals(448_251.9, eiffel.east, 1.0)
        assertEquals(5_411_932.7, eiffel.north, 1.0)
        assertEquals("30T", Grids.utm(point)!!.zone)
        assertTrue("south of the equator", Grids.utm(LatLon(-33.8568, 151.2153))!!.let { it.zone == "56H" && abs(it.north - 6_252_000) < 1_500 })
        assertNull(Grids.utm(LatLon(-85.0, 0.0)))

        // The origin of the projection, then its constants say where it is on the grid.
        val origin = Grids.lambert93(LatLon(46.5, 3.0))!!
        assertEquals(700_000.0, origin.east, 0.01)
        assertEquals(6_600_000.0, origin.north, 0.05)
        assertNull(Grids.lambert93(LatLon(52.5, 13.4)))
        assertEquals("700\u202F000\u00A0E  6\u202F600\u202F000\u00A0N", origin.written())

        assertEquals("8FVC9G8F+6X", Grids.plusCode(LatLon(47.365590, 8.524997)))
        assertEquals("7FG49QCJ+2V", Grids.plusCode(LatLon(20.3700625, 2.7821875)))
        assertEquals("4VCPPQGP+Q9", Grids.plusCode(LatLon(-41.2730625, 174.7859375)))
    }

    @Test
    fun theSun() {
        val paris = ZoneId.of("Europe/Paris")
        val day = Sun.on(LocalDate.of(2026, 12, 17), point)
        fun minutes(i: java.time.Instant?) = i!!.atZone(paris).let { it.hour * 60 + it.minute }
        assertEquals(8 * 60 + 39, minutes(day.rise), 3)
        assertEquals(17 * 60 + 17, minutes(day.set), 3)
        assertTrue(Sun.on(LocalDate.of(2026, 6, 21), LatLon(70.0, 25.0)).alwaysUp)
        assertFalse(Sun.on(LocalDate.of(2026, 12, 21), LatLon(70.0, 25.0)).alwaysUp)
        assertNull(Sun.on(LocalDate.of(2026, 12, 21), LatLon(70.0, 25.0)).rise)
    }

    private fun assertEquals(expected: Int, actual: Int, within: Int) = assertTrue("expected about $expected, got $actual", abs(expected - actual) <= within)

    private fun around(service: Service, name: String): List<Nearby> {
        val bytes = java.io.File("../testdata/tiles/$name.mvt").readBytes()
        return Surroundings.read(service, VectorTile.read(bytes, Surroundings.layers(service)), Mercator.tile(point, if (service == Service.Esri) 16 else 17), point, "fr")
    }

    @Test
    fun whatIsAroundByEachService() {
        val tilequery = PointLookup.read(Http.JSON.parseToJsonElement(java.io.File("../testdata/answers/tilequery.json").readText()), "fr")
        val lists = mapOf(Service.Mapbox to tilequery.first, Service.Here to around(Service.Here, "here"), Service.TomTom to around(Service.TomTom, "tomtom"), Service.Esri to around(Service.Esri, "esri"))
        for ((service, list) in lists) {
            println("--- $service"); list.forEach { println("  ${"%5.1f".format(it.distance)}  ${it.trait} ${it.name} (${it.kind}) ${it.heightM ?: ""}") }
            assertTrue("$service", list.size >= 4)
            assertEquals("nearest first", list.sortedBy { it.distance }, list)
            assertTrue("$service: within reach", list.all { it.distance <= if (it.trait == Trait.Locality) 1_000.0 else 60.5 })
            assertTrue("$service knows the square", list.any { it.trait == Trait.Road && Surroundings.spelled(it.name!!) == "place des eclipses" })
        }
        // The highest contour the point is inside of, and ten meters above it.
        assertEquals(40..50, tilequery.second)

        val all = Surroundings.merge(lists.values.toList())
        println("--- merged"); all.forEach { println("  ${"%5.1f".format(it.distance)}  ${it.trait} ${it.name} (${MapWords.of(it.kind ?: "", "fr")}) ${it.heightM ?: ""} ${it.by}") }
        val square = all.single { it.trait == Trait.Road && it.name!!.folded() == "place des eclipses" }
        assertEquals(Service.entries.toSet(), square.by)
        assertEquals("one building at the point", listOf("Collégiale Sainte-Lune"), all.filter { it.trait == Trait.Building && it.here }.map { it.name })
        assertTrue("each is where its distance says", all.all { abs(Geodesy.quick(point, it.at!!) - it.distance) < 2 })
        assertEquals("one locality", 1, all.count { it.trait == Trait.Locality })
        assertTrue("no operator's identifier", all.none { it.name?.contains("SIL01") == true })
        assertEquals("Sillage Sainte-Lune-Parking-Arceau", Surroundings.name("Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q"))
        assertEquals("Hôtel 1900", Surroundings.name("Hôtel 1900"))
        assertEquals("nothing twice", all.size, all.distinctBy { Triple(it.trait, it.name?.folded(), it.kind) }.size)
    }

    @Test
    fun brokenTilesAreRefused() {
        val bytes = java.io.File("../testdata/tiles/here.mvt").readBytes()
        val failures = (1..60).count { runCatching { VectorTile.read(bytes.copyOf(bytes.size * it / 61), Surroundings.layers(Service.Here)) }.exceptionOrNull() is IOException }
        assertTrue("$failures", failures >= 55)
        assertTrue(runCatching { VectorTile.read("<html>not a tile</html>".toByteArray(), setOf("roads")) }.isFailure)
        assertTrue(VectorTile.read(ByteArray(0), setOf("roads")).layers.isEmpty())
    }

    @Test
    fun heightsAreCompared() {
        assertEquals(1.0, PointLookup.meters(0xFF0186AA.toInt())!!, 1e-9)
        assertNull(PointLookup.meters(0xFF000000.toInt()))
        val h = PointInfo(mapOf(Service.Here to 9.0, Service.TomTom to 8.2, Service.Esri to 31.0), 0..10).height!!
        assertEquals(9.0, h.value, 0.0)
        assertEquals(setOf(Service.Mapbox, Service.Here, Service.TomTom), h.agree)
        assertEquals(setOf(Service.Esri), h.differ.keys)
        assertNotNull(PointInfo(band = 10..20).height)
        assertNull(PointInfo().height)
    }

    @Test
    fun oneAddressFillsAnother() {
        val a = Address(line = "3 Place des Éclipses", city = "Sainte-Lune").or(Address(line = "autre", postcode = "96100", district = "Haute-Rive"))
        assertEquals(Address(line = "3 Place des Éclipses", city = "Sainte-Lune", postcode = "96100", district = "Haute-Rive"), a)
    }
}

/** What the review sites answer, in the shape of their real answers; the people and their words are made up. */
class ReviewsTest {
    private fun json(text: String) = Http.JSON.parseToJsonElement(text)

    @Test
    fun yelp() {
        val b = json("""{"id": "abc", "name": "Le Comptoir des Marées", "image_url": "https://s3-media0.fl.yelpcdn.com/x/o.jpg", "url": "https://www.yelp.fr/biz/x", "review_count": 144, "rating": 3.6, "price": "€€€", "coordinates": {"latitude": 46.11622, "longitude": -0.43185}, "phone": "+33 5 36 49 01 42"}""")
        val o = Reviews.yelpOpinion(b)!!
        assertEquals(3.6, o.rating!!, 0.0)
        assertEquals(144, o.count)
        assertEquals("€€€", o.price)
        assertTrue(Agreement.same(Place("Le Comptoir des Marées", LatLon(46.1161, -0.4319), Kind.Place, null), Reviews.yelpPlace(b)!!))
        assertNull("no review, no opinion", Reviews.yelpOpinion(json("""{"id": "x", "review_count": 0}""")))
        val r = Reviews.yelpReviews(json("""{"reviews": [{"id": "1", "url": "https://www.yelp.fr/biz/x?hrid=1", "text": "Très bien !\n\nService  rapide...", "rating": 5, "time_created": "2024-02-16 07:44:18", "user": {"name": "Camille T."}}, {"text": ""}], "total": 144}"""))
        assertEquals("Très bien !\nService  rapide...", r.single().text)
        assertEquals(LocalDate.of(2024, 2, 16), r.single().date)
    }

    @Test
    fun tripadvisor() {
        val d = json("""{"id": 9000417, "names": [{"language": "en", "value": "Le Comptoir des Marées", "primary": true}], "status": {"value": "OPEN"}, "coordinates": {"latitude": 46.1161850, "longitude": -0.4318730}, "phone_numbers": [{"value": "+33 5 36 49 01 42", "type": "phone"}],
            "urls": {"tripadvisor": {"main": "https://www.tripadvisor.com/Restaurant_Review-x.html"}}, "price_level": "Mid Range",
            "traveler_ratings": {"overall": {"rating": 3.6, "count": 2471}, "breakdowns": [{"count": 216, "rating": 1}, {"count": 243, "rating": 2}, {"count": 433, "rating": 3}, {"count": 883, "rating": 4}, {"count": 696, "rating": 5}], "subratings": [{"type": "RATE_SERVICE", "rating": 3.6, "type_name": "Service"}]}}""")
        assertTrue(Agreement.same(Place("Le Comptoir des Marées", LatLon(46.1161, -0.4319), Kind.Place, null), Reviews.tripPlace(d)!!))
        val o = Reviews.tripOpinion(d)!!
        assertEquals(3.6, o.rating!!, 0.0)
        assertEquals(o.count, o.stars.values.sum())
        assertEquals(listOf("Service" to 3.6), o.parts)
        assertFalse(o.closed)
        val r = Reviews.tripReviews(json("""{"data": [{"id": 1, "publish_ts": "2026-12-06T18:20:04.414Z", "rating": 4, "url": "https://www.tripadvisor.com/r1", "user": {"username": "camille96"}, "title": [{"language": "fr", "value": "Bon moment", "primary": true}], "text": [{"language": "fr", "value": "Cadre agréable.", "primary": true}]}]}"""))
        assertEquals("Bon moment", r.single().title)
        assertEquals(LocalDate.of(2026, 12, 6), r.single().date)
    }

    @Test
    fun theRightPlaceOnTripadvisor() {
        fun there(name: String, lat: Double, lon: Double) = json("""{"id": 1, "names": [{"value": "$name"}], "coordinates": {"latitude": $lat, "longitude": $lon}}""")
        fun fits(name: String, kind: Kind, other: String, metersEast: Double) =
            Reviews.fit(Place(name, LatLon(46.118, -0.43), kind, null, address = Address(city = "Sainte-Lune")), Geodesy.destination(LatLon(46.118, -0.43), 90.0, metersEast).let { there(other, it.lat, it.lon) }) > 0
        // Its names as it writes them: with the town after them, without accents, or shorter than ours.
        assertTrue(fits("Le Sextant", Kind.Bar, "Restaurant Le Sextant Sainte-Lune", 5.0))
        assertTrue(fits("Astrolabe-Sainte-Lune le Grand Hôtel", Kind.Hotel, "Astrolabe Sainte Lune Le Grand Hotel", 1.0))
        assertTrue(fits("Chapelle Saint-Elme", Kind.Worship, "Chapelle Saint-Elme Sainte-Lune", 14.0))
        assertTrue(fits("Zodiaque St Hélier", Kind.Cinema, "Zodiaque", 11.0))
        assertTrue(fits("Jardin du Cloître", Kind.Park, "Jardin du Cloître Sainte-Lune", 227.0))
        assertFalse("a game in the museum", fits("Musée du Cadran", Kind.Culture, "Chasse Au Trésor Musée Du Cadran", 8.0))
        assertFalse("a restaurant by the park", fits("Jardin du Cloître", Kind.Park, "Les Lucioles Jardin du Cloître", 572.0))
        assertFalse("another shop of the chain", fits("Au Croissant de Lune", Kind.Bakery, "Au Croissant De Lune", 490.0))
        assertFalse("a neighbour", fits("Au Croissant de Lune", Kind.Bakery, "L'Heure Bleue Café", 29.0))
    }

    @Test
    fun anAllowanceGivenOnceDoesNotComeBack() {
        var month = java.time.YearMonth.of(2026, 12)
        val quota = Quota(Memory()) { month }
        repeat(quota.left(Product.TripadvisorContent)) { quota.spend(Product.TripadvisorContent) }
        quota.spend(Product.MapboxSearch, 10)
        assertEquals(0, quota.left(Product.TripadvisorContent))
        assertTrue(runCatching { quota.spend(Product.TripadvisorContent) }.isFailure)
        // A new month gives the monthly ones back, not this one.
        month = month.plusMonths(1)
        quota.spend(Product.MapboxSearch)
        assertEquals(1, quota.used.value[Product.MapboxSearch])
        assertEquals(0, quota.left(Product.TripadvisorContent))
    }
}
