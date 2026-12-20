package org.beyondmaps

import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.*
import org.beyondmaps.data.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

/** Reading what the services answer: answers made up in the format of each, in a town that does not exist (testdata/README.md). */
class ServicesTest {
    private fun text(name: String) = java.io.File("../testdata/answers/$name.json").readText()
    private fun json(name: String): JsonElement = Http.JSON.parseToJsonElement(text(name))

    private val mapbox = json("mapbox_forward")["features"].list.mapNotNull(MapboxPlaces::place)
    private val here = json("here_discover")["items"].list.mapNotNull(HerePlaces::place)
    private val tomtom = json("tomtom_discover")["results"].list.mapNotNull(TomTomPlaces::place)
    private val esri = json("esri_find")["candidates"].list.mapNotNull { EsriPlaces.place(it["attributes"], it["location"], it["address"].str) }

    @Test
    fun oneRestaurantFourServices() {
        for (list in listOf(mapbox, here, tomtom, esri)) {
            val p = list.first()
            assertEquals("Le Comptoir des Marées", p.name)
            assertEquals("14", p.address.number)
            assertEquals("96100", p.address.postcode)
            assertEquals("Sainte-Lune", p.address.city)
            assertEquals("${p.service}", Kind.Food, p.kind)
            assertEquals("${p.service}: ${p.where}", false, p.where!!.startsWith("Le Comptoir"))
            assertTrue("${p.service}: ${p.where}", p.where!!.contains("Rue des Marées"))
        }
        val merged = Agreement.merge(mapOf(Service.Mapbox to mapbox, Service.Here to here, Service.TomTom to tomtom, Service.Esri to esri))
        val found = merged.first()
        assertEquals(Service.entries.toSet(), found.services)
        // One number, written three ways by the four.
        assertEquals(3, found.by.values.map { it.phone }.toSet().size)
        assertTrue(found.best.phone!!.filter(Char::isDigit).endsWith("536490142"))
        assertEquals("FR", found.best.address.countryCode)

        val thursday = ZonedDateTime.of(2026, 12, 17, 13, 0, 0, 0, ZoneId.of("Europe/Paris"))
        val facts = Facts(found.by, thursday)
        assertEquals(Service.entries.toSet(), facts.position!!.agree)
        assertTrue(facts.address.toString(), facts.address!!.agree.size >= 3)
        // The services do not agree on when it opens: the disagreement is kept, not hidden.
        assertNotNull(facts.hours)
        assertTrue(facts.hours.toString(), facts.hours!!.differ.isNotEmpty())
        assertEquals(listOf("12:00–14:00", "19:15–22:00"), tomtom.first().hours!!.ranges(DayOfWeek.THURSDAY))
        assertEquals(listOf("12:00–22:00"), mapbox.first().hours!!.ranges(DayOfWeek.THURSDAY))
    }

    @Test
    fun addressesAtAPoint() {
        val all = mapOf(
            Service.Mapbox to json("mapbox_reverse")["features"].list.firstNotNullOf(MapboxPlaces::place),
            Service.Here to json("here_reverse")["items"].list.firstNotNullOf(HerePlaces::place),
            Service.TomTom to json("tomtom_reverse")["results"].list.firstNotNullOf(TomTomPlaces::place),
            Service.Esri to json("esri_reverse").let { EsriPlaces.place(it["address"], it["location"], null)!! },
        )
        for ((s, p) in all) {
            assertTrue("$s: $p", p.kind.isAddress)
            assertEquals("$s", "Sainte-Lune", p.address.city)
            assertNotNull("$s: $p", p.address.line)
            assertTrue("$s: ${p.name}", p.name.isNotBlank() && !p.name.contains("96100"))
        }
        assertNotNull(Facts(all).address)
    }

    @Test
    fun suggestionsWhileTyping() {
        val items = json("here_autosuggest")["items"].list.mapNotNull(HerePlaces::place)
        assertTrue(items.size >= 5)
        assertTrue(items.all { it.name.startsWith("Croq'Lune") })
        // One of the eight is the car park of one of the snack bars.
        assertEquals(listOf(Kind.Food, Kind.Parking), items.map { it.kind }.distinct())
        assertTrue(items.count { it.hours != null } >= 4)
    }

    @Test
    fun aDriveWithMapbox() {
        val route = MapboxDirections.parse(text("mapbox_drive"), "https://example", TravelMode.Drive).single()
        assertTrue(route.distanceM > 20_000 && route.durationS > 900)
        assertEquals("depart", route.steps.first().maneuver.type)
        assertEquals("arrive", route.steps.last().maneuver.type)
        assertTrue(route.steps.drop(1).all { it.road != null })
        assertTrue(route.steps.any { it.prompts.size >= 2 })
        assertTrue("lanes", route.steps.any { s -> s.lanes.size >= 2 && s.lanes.any { it.use != null } && s.lanes.any { it.use == null } })
        assertTrue("congestion", route.congestion.isNotEmpty() && route.congestion.last().to == route.geometry.size - 1)
        assertTrue("limits", route.limits.any { it.value == 90.0 } && route.limits.any { it.value in 30.0..50.0 })
        assertEquals(route.distanceM, Geodesy.length(route.geometry), route.distanceM * 0.01)
    }

    @Test
    fun aDriveWithHere() {
        val route = HereRouting.parse(json("here_drive"), TravelMode.Drive).first()
        assertTrue(route.toll!!.amount > 20 && route.toll!!.currency == "EUR")
        assertTrue(route.hasToll)
        assertTrue(route.limits.any { it.value == 130.0 })
        assertTrue(route.steps.none { it.instruction.endsWith("km.") })
        assertTrue(route.summary.contains("A97"))
    }

    @Test
    fun aRideWithValhalla() {
        val route = ValhallaRouting.parse(json("valhalla_bike"), TravelMode.Cycle).first()
        assertTrue(route.distanceM in 1_500.0..4_000.0)
        assertEquals(route.distanceM, Geodesy.length(route.geometry), route.distanceM * 0.02)
        assertEquals("arrive", route.steps.last().maneuver.type)
    }

    private object Words : TransitWords {
        override fun walkTo(place: String) = "Walk to $place"
        override fun take(line: String, towards: String?, from: String) = "Take $line towards $towards at $from"
        override fun arriveAt(place: String) = "Arrive at $place"
        override val start = "start"
        override val destination = "destination"
    }

    @Test
    fun publicTransport() {
        val routes = Transitous.itineraries(json("transit_plan"), Words)
        assertTrue(routes.size >= 3)
        for (r in routes) {
            assertEquals("WALK", r.legs.first().mode)
            assertEquals("destination", r.legs.last().to.name)
            assertTrue(r.arrival!! > r.departure!!)
            assertEquals(r.legs.size + 1, r.steps.size)
        }
        val tram = routes.first().legs.first { !it.isWalk }
        assertEquals(Kind.Tram, tram.kind)
        assertNotNull(tram.color)
        assertTrue(tram.stops.isNotEmpty())

        val departures = Transitous.departures(json("transit_departures"))
        assertTrue(departures.size in 10..30)
        assertTrue(departures.zipWithNext().all { (a, b) -> a.time <= b.time })
        // The same tram, published by two feeds, is listed once.
        val keys = departures.map { listOf(it.line, it.headsign, it.scheduled, it.stop.name) }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun namesOfTheSamePlace() {
        fun p(name: String, kind: Kind, lat: Double = 46.118, phone: String? = null, service: Service = Service.Here) = Place(name, LatLon(lat, -0.43), kind, service, phone = phone)
        assertTrue(Agreement.same(p("E.SOLSTICE Relais Sainte-Lune", Kind.Fuel), p("Solstice", Kind.Fuel)))
        assertTrue(Agreement.same(p("Café de l'Hôtel", Kind.Cafe), p("cafe hotel", Kind.Food)))
        assertTrue(Agreement.same(p("Chez Zoé", Kind.Food, phone = "+33 5 36 49 01 42"), p("Le Bistrot", Kind.Food, phone = "0536490142")))
        assertEquals(false, Agreement.same(p("Gare de Sainte-Lune", Kind.Rail), p("Parking Gare de Sainte Lune", Kind.Parking)))
        assertEquals(false, Agreement.same(p("Croq'Lune", Kind.Food), p("Croq'Lune", Kind.Food, lat = 46.128)))
        assertEquals(false, Agreement.same(p("Pharmacie des Trois-Comètes", Kind.Pharmacy), p("Pharmacie de la Collégiale", Kind.Pharmacy)))
    }

    /** One language it does not know, and Tripadvisor refuses the whole request: this is the list its refusal gives. */
    @Test
    fun tripadvisorIsAskedInALanguageItKnows() {
        val known = ("ar, ar-EG, da-DK, de-AT, de-CH, de-DE, el-GR, en-AU, en-CA, en-HK, en-IE, en-IN, en-MY, en-NZ, en-PH, en-SG, en-UK, en-US, en-ZA, es-AR, es-CL, es-CO, es-ES, es-MX, es-PE, es-VE, " +
            "fi, fr-BE, fr-CA, fr-CH, fr-FR, he-IL, hu, id-ID, it-CH, it-IT, ja-JP, ko-KR, nl-BE, nl-NL, no-NO, pl, pt-BR, pt-PT, ru-RU, sv-SE, th-TH, tr-TR, vi-VN, zh, zh-CN, zh-HK, zh-TW").split(", ")
        for (language in listOf("fr", "en", "de", "")) assertTrue(language, Reviews.tripLocale(language) in known)
    }

    @Test
    fun errorsAreNamedAndKeysLeftOut() {
        val e = Http.failure("Esri", 498, "token abcdefgh is invalid", "abcdefgh")
        assertEquals(Failure.KeyRefused, e.failure)
        assertEquals(false, "abcdefgh" in e.message.orEmpty())
        assertEquals(Failure.RateLimited, Http.failure("HERE", 429, "", "").failure)
        val denied = runCatching { checked(Http.JSON.parseToJsonElement("""{"error":{"code":498,"message":"Invalid Token","details":[]}}""")) }.exceptionOrNull() as ServiceException
        assertEquals(Failure.KeyRefused, denied.failure)
    }

    @Test
    fun staysWithinTheFreeAllowance() {
        val quota = Quota(null) { java.time.YearMonth.of(2026, 12) }
        val free = Product.HereImport.free!!
        quota.spend(Product.HereImport, free * 95 / 100)
        assertEquals(Failure.OverAllowance, (runCatching { quota.spend(Product.HereImport) }.exceptionOrNull() as ServiceException).failure)
        quota.stayFree = false
        quota.spend(Product.HereImport)
        assertEquals(free * 95 / 100 + 1, quota.used.value[Product.HereImport])
        assertNull(runCatching { Quota(null).spend(Product.Transitous, 1_000_000) }.exceptionOrNull())
    }

    /** An allowance given once for life: what was spent of it before the app counted is counted too. */
    @Test
    fun countsWhatWasSpentBefore() {
        val quota = Quota(null)
        val product = Product.TripadvisorContent
        assertEquals(950 - product.before, quota.left(product))
        quota.spend(product, 3)
        quota.refund(product, 2)
        assertEquals(949 - product.before, quota.left(product))
        quota.refund(product, 10)
        assertEquals(product.before, quota.used.value[product])
    }
}
