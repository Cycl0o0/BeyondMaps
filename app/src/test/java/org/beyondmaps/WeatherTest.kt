package org.beyondmaps

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.beyondmaps.core.Expected
import org.beyondmaps.core.Forecasts
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Reading
import org.beyondmaps.core.Sky
import org.beyondmaps.core.WeatherPlace
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Http
import org.beyondmaps.data.Product
import org.beyondmaps.data.Quota
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Weather
import org.beyondmaps.data.get
import org.beyondmaps.data.list
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/**
 * The weather. The answers read here have AccuWeather's shape, with a place and figures made up for these tests: its
 * terms let its own data be kept two weeks, and a test stays longer than that.
 */
class WeatherTest {
    private fun text(name: String) = java.io.File("../testdata/answers/accuweather_$name.json").readText()
    private fun json(name: String): JsonElement = Http.JSON.parseToJsonElement(text(name))

    /** 2026-12-19 at 08:00 in Paris. */
    private val eight: Instant = Instant.ofEpochSecond(1_797_663_600)
    private fun at(hours: Double): Instant = eight.plusSeconds((hours * 3600).toLong())

    private val hours = json("hours").list.mapNotNull(Weather::hour)
    private val days = Weather.outlook(json("days"))!!.days

    // ----- What the app decides -----

    @Test
    fun everyPictureOfAccuWeatherHasOneOfTheApps() {
        val unused = setOf(9, 10, 27, 28)
        for (icon in 1..44) if (icon in unused) assertNull("$icon", Sky.of(icon)) else assertNotNull("$icon", Sky.of(icon))
        assertNull(Sky.of(0))
        assertNull(Sky.of(45))
        assertNull(Sky.of(null))
        assertEquals(Sky.Sun, Sky.of(1))
        assertEquals(Sky.SunCloud, Sky.of(6))
        assertEquals(Sky.Rain, Sky.of(12))
        assertEquals(Sky.Storm, Sky.of(15))
        assertEquals(Sky.Snow, Sky.of(22))
        assertEquals(Sky.Ice, Sky.of(26))
        assertEquals(Sky.Moon, Sky.of(33))
        assertEquals(Sky.MoonCloud, Sky.of(38))
        // By night, the rain and the storms are drawn as by day.
        assertEquals(Sky.Rain, Sky.of(40))
        assertEquals(Sky.Storm, Sky.of(42))
    }

    @Test
    fun theWeatherIsAskedByTheSquare() {
        val point = LatLon(46.1180, -0.4298)
        val cell = Forecasts.cell(point)
        assertEquals(LatLon(46.125, -0.425), cell)
        // Anywhere in the square, the same middle; next to it, another.
        assertEquals(cell, Forecasts.cell(LatLon(46.1001, -0.4499)))
        assertEquals(cell, Forecasts.cell(LatLon(46.1499, -0.4001)))
        assertEquals(LatLon(46.175, -0.425), Forecasts.cell(LatLon(46.1501, -0.4298)))
        assertEquals(LatLon(46.125, -0.475), Forecasts.cell(LatLon(46.1180, -0.4501)))
        // The middle is never far: under four kilometers here.
        assertTrue(Geodesy.distance(point, cell) < 4_000)
        // South of the equator and west of Greenwich, squares go the same way.
        assertEquals(LatLon(-33.875, 151.225), Forecasts.cell(LatLon(-33.8688, 151.2093)))
        assertEquals(LatLon(0.025, -0.025), Forecasts.cell(LatLon(0.0001, -0.0001)))
        // No square past the ends of the Earth.
        for (p in listOf(LatLon(90.0, 180.0), LatLon(-90.0, -180.0), LatLon(89.99, 179.99))) {
            val c = Forecasts.cell(p)
            assertTrue("$c", c.lat in -90.0..90.0 && c.lon in -180.0..180.0)
        }
    }

    @Test
    fun degreesAreReadWhole() {
        assertEquals("7°", Reading(7.4, "C").degrees)
        assertEquals("8°", Reading(7.5, "C").degrees)
        assertEquals("0°", Reading(-0.4, "C").degrees)
        assertEquals("\u22123°", Reading(-2.6, "C").degrees)
        assertEquals("19\u00A0km/h", Reading(18.5, "km/h").whole)
    }

    @Test
    fun aPlaceIsNamedWithItsTown() {
        val place = Weather.place(json("place"))!!
        assertEquals(WeatherPlace("9000001", "Vieux-Port", "Sainte-Lune", "Haute-Rive", "France", "Europe/Paris"), place)
        // The town, not the part of it the middle of the square falls in.
        assertEquals("Sainte-Lune", place.label)
        assertEquals("Vieux-Port, Haute-Rive", place.copy(city = null).label)
        assertEquals("Vieux-Port", place.copy(city = null, area = null).label)
        // A town that bears the name of what is around it is said once.
        assertEquals("Paris", place.copy(name = "Paris", city = null, area = "Paris").label)
        assertNull(Weather.place(Http.JSON.parseToJsonElement("null")))
        assertNull(Weather.place(Http.JSON.parseToJsonElement("""{"LocalizedName":"Nowhere"}""")))
    }

    @Test
    fun nowIsReadInThePersonsUnits() {
        val metric = Weather.now(json("now")[0], imperial = false)!!
        assertEquals(eight.plusSeconds(21 * 60), metric.at)
        assertEquals("Averses", metric.text)
        assertEquals(12, metric.icon)
        assertFalse(metric.daylight)
        assertEquals(Reading(7.4, "C"), metric.temperature)
        assertEquals("0°", metric.feels!!.degrees)
        assertEquals(88, metric.humidity)
        assertEquals(Reading(18.5, "km/h"), metric.wind!!.speed)
        assertEquals("OSO", metric.wind!!.from)
        assertEquals(248, metric.wind!!.degrees)
        assertEquals(Reading(33.3, "km/h"), metric.gust)
        assertEquals(0, metric.uv)
        assertEquals("Minimum", metric.uvText)
        assertEquals(Reading(8.0, "km"), metric.visibility)
        assertEquals(95, metric.cloud)
        assertEquals(Reading(1004.0, "mb"), metric.pressure)
        assertTrue(metric.link!!.endsWith("/current-weather/9000001"))

        val imperial = Weather.now(json("now")[0], imperial = true)!!
        assertEquals(Reading(45.0, "F"), imperial.temperature)
        assertEquals(Reading(11.5, "mi/h"), imperial.wind!!.speed)
        assertEquals(Reading(29.65, "inHg"), imperial.pressure)
        // Its words do not depend on the units.
        assertEquals(metric.text, imperial.text)
    }

    @Test
    fun whatIsMissingIsMissingNotAFailure() {
        val bare = Http.JSON.parseToJsonElement("""{"EpochTime":1797664860,"WeatherText":"Nuageux","WeatherIcon":7,"Temperature":{"Metric":{"Value":9.0,"Unit":"C"}}}""")
        val now = Weather.now(bare, imperial = false)!!
        assertEquals("9°", now.temperature.degrees)
        assertNull(now.feels)
        assertNull(now.wind)
        assertNull(now.humidity)
        assertNull(now.link)
        // Without a temperature, a sky or an hour, there is nothing to show.
        assertNull(Weather.now(Http.JSON.parseToJsonElement("""{"EpochTime":1797664860,"WeatherText":"Nuageux","WeatherIcon":7}"""), false))
        assertNull(Weather.now(Http.JSON.parseToJsonElement("""{"WeatherText":"Nuageux","WeatherIcon":7,"Temperature":{"Metric":{"Value":9.0,"Unit":"C"}}}"""), false))
        // Asked in the other units, the same answer has no figure.
        assertNull(Weather.now(bare, imperial = true))
    }

    @Test
    fun theHoursToCome() {
        // Thirteen in the answer; one lost its temperature.
        assertEquals(13, json("hours").list.size)
        assertEquals(12, hours.size)
        assertEquals(at(1.0), hours.first().at)
        assertEquals(at(12.0), hours.last().at)
        assertEquals("Averses", hours.first().text)
        assertEquals(Reading(7.6, "C"), hours.first().temperature)
        assertEquals(80, hours.first().chance)
        assertTrue(hours.first().daylight)
        assertFalse(hours.last().daylight)
        assertEquals("F", json("hours_imperial").list.mapNotNull(Weather::hour).first().temperature.unit)
    }

    @Test
    fun theDaysToCome() {
        val outlook = Weather.outlook(json("days"))!!
        assertEquals("Averses jusqu'en début d'après-midi", outlook.headline)
        assertEquals(5, days.size)
        val today = days.first()
        assertEquals(LocalDate.of(2026, 12, 19), today.date)
        // A day of AccuWeather begins at seven.
        assertEquals(at(-1.0), today.from)
        assertEquals("6°", today.low.degrees)
        assertEquals("11°", today.high.degrees)
        assertEquals("Averses le matin", today.day.text)
        assertEquals(81, today.day.chance)
        assertEquals(35, today.night.icon)
        assertEquals("\u22123°", days[3].low.degrees)
        assertEquals("Neige, 2 à 4 cm", days[3].day.text)
        // Its day until seven in the evening, then its night until the next morning.
        assertEquals(today.day, today.half(at(10.9)))
        assertEquals(today.night, today.half(at(11.0)))
        assertEquals(today.night, today.half(at(22.9)))
        assertNull(Weather.outlook(Http.JSON.parseToJsonElement("""{"Headline":{"Text":"Rien"},"DailyForecasts":[]}""")))
    }

    @Test
    fun whatIsExpectedAtAMoment() {
        // Within an hour: that hour.
        assertEquals(hours[0], Forecasts.hour(hours, at(1.0)))
        assertEquals(hours[0], Forecasts.hour(hours, at(1.99)))
        assertEquals(hours[1], Forecasts.hour(hours, at(2.0)))
        assertEquals(hours[11], Forecasts.hour(hours, at(12.99)))
        // What is left of the hour before the first is told by the first.
        assertEquals(hours[0], Forecasts.hour(hours, at(0.4)))
        assertNull(Forecasts.hour(hours, at(-0.1)))
        assertNull(Forecasts.hour(hours, at(13.0)))
        assertNull(Forecasts.hour(emptyList(), at(1.0)))

        assertEquals(days[0], Forecasts.day(days, at(-1.0)))
        // After midnight, the night still belongs to the day before.
        assertEquals(days[0], Forecasts.day(days, at(22.5)))
        assertEquals(days[1], Forecasts.day(days, at(23.0)))
        assertNull(Forecasts.day(days, at(-1.1)))
        assertNull(Forecasts.day(days, at(-1.0 + 5 * 24)))

        // The hours while they reach, then the half of a day, then nothing.
        assertEquals(Expected.AtHour(hours[3]), Forecasts.expected(hours, days, at(4.5)))
        val tonight = Forecasts.expected(hours, days, at(14.0)) as Expected.OnDay
        assertEquals(days[0], tonight.day)
        assertEquals(days[0].night, tonight.half)
        assertEquals(12, tonight.chance)
        val snow = Forecasts.expected(hours, days, at(-1.0 + 3 * 24 + 5)) as Expected.OnDay
        assertEquals(22, snow.icon)
        assertEquals("Neige, 2 à 4 cm", snow.text)
        assertNull(Forecasts.expected(hours, days, at(6.0 * 24)))
        // Without hours, the day answers alone.
        assertEquals(Expected.OnDay(days[0], days[0].day), Forecasts.expected(emptyList(), days, at(4.5)))
    }

    @Test
    fun whatIsOverIsNotShown() {
        assertEquals(12, Forecasts.ahead(hours, at(1.5)).size)
        assertEquals(hours.drop(1), Forecasts.ahead(hours, at(2.0)))
        assertEquals(hours.drop(3).take(4), Forecasts.ahead(hours, at(4.2), 4))
        assertTrue(Forecasts.ahead(hours, at(13.0)).isEmpty())
        assertEquals(days, Forecasts.ahead(days, at(0.0)))
        assertEquals(days.drop(1), Forecasts.ahead(days, at(23.0)))
    }

    // ----- What is asked of AccuWeather, and how often -----

    /** The network, played: every request is noted, and answered from the files or as [refuse] says. */
    private inner class Wire(var refuse: Int? = null, var sea: Boolean = false) {
        val asked = ArrayList<Request>()
        val http = Http(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            synchronized(asked) { asked += request }
            val path = request.url.encodedPath
            val metric = request.url.queryParameter("metric") != "false"
            val body = when {
                refuse != null -> """{"detail":"no"}"""
                "/geoposition/" in path -> if (sea) "null" else text("place")
                "/currentconditions/" in path -> text("now")
                "/hourly/" in path -> text(if (metric) "hours" else "hours_imperial")
                else -> text(if (metric) "days" else "days_imperial")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(refuse ?: 200).message("").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val paths get() = asked.map { it.url.encodedPath }
    }

    private class World(val wire: Wire, private val key: String = "kkkk-test-key") {
        var time = 1_797_663_600_000L
        var language = "fr"
        var imperial = false
        val prefs = Memory()
        val quota = Quota(Memory())
        fun weather() = Weather(wire.http, quota, key, { language }, { imperial }, prefs) { time }
        val weather = weather()
        val used get() = quota.used.value[Product.AccuWeather]
    }

    private val centre = LatLon(46.1180, -0.4298)

    private fun failure(block: suspend () -> Unit): Failure = try {
        runBlocking { block() }
        fail("answered").let { throw IllegalStateException() }
    } catch (e: ServiceException) {
        e.failure
    }

    @Test
    fun accuWeatherLearnsTheSquareNotThePoint() = runBlocking {
        val w = World(Wire())
        val place = w.weather.place(centre)
        assertEquals("Vieux-Port", place.name)
        val request = w.wire.asked.single()
        assertEquals("dataservice.accuweather.com", request.url.host)
        assertTrue(request.isHttps)
        assertEquals("/locations/v1/cities/geoposition/search", request.url.encodedPath)
        assertEquals("46.125,-0.425", request.url.queryParameter("q"))
        assertFalse("${request.url}", "46.11" in request.url.toString() || "0.429" in request.url.toString())
        assertEquals("fr-fr", request.url.queryParameter("language"))
        // The key goes in a header, never in the address.
        assertEquals("Bearer kkkk-test-key", request.header("Authorization"))
        assertFalse("kkkk" in request.url.toString())
    }

    @Test
    fun aSquareIsAskedOnce() = runBlocking {
        val w = World(Wire())
        val first = w.weather.place(centre)
        assertEquals(first, w.weather.place(LatLon(46.1011, -0.4033)))
        assertEquals(1, w.wire.asked.size)
        assertEquals(1, w.used)
        w.weather.place(LatLon(46.2, -0.4298))
        assertEquals(2, w.wire.asked.size)
        assertEquals(2, w.used)
    }

    @Test
    fun aPlaceIsKeptThirteenDaysEvenClosed() = runBlocking {
        val w = World(Wire())
        val place = w.weather.place(centre)
        // The app starts again: nobody is asked.
        assertEquals(place, w.weather().place(centre))
        assertEquals(1, w.wire.asked.size)
        w.time += 12L * 24 * 3600 * 1000
        assertEquals(place, w.weather().place(centre))
        assertEquals(1, w.wire.asked.size)
        // Its terms allow two weeks: after thirteen days it is asked again, and the old answer leaves the phone.
        w.time += 2L * 24 * 3600 * 1000
        val later = w.weather()
        assertTrue(w.prefs.all.isEmpty())
        later.place(centre)
        assertEquals(2, w.wire.asked.size)
        assertEquals(1, w.prefs.all.size)
        // In the other language its name may differ: it is asked for apart.
        w.language = "en"
        later.place(centre)
        assertEquals("en-us", w.wire.asked.last().url.queryParameter("language"))
        assertEquals(3, w.wire.asked.size)
    }

    @Test
    fun lookingTwiceCostsOneRequest() = runBlocking {
        val w = World(Wire())
        val place = w.weather.place(centre)
        assertNull(w.weather.known(centre))
        val now = w.weather.now(place)
        assertEquals(now, w.weather.now(place))
        assertEquals(place to now, w.weather.known(LatLon(46.11, -0.41)))
        assertNull(w.weather.known(LatLon(46.2, -0.41)))
        w.weather.hours(place)
        w.weather.hours(place)
        w.weather.days(place)
        w.weather.days(place)
        assertEquals(listOf("/locations/v1/cities/geoposition/search", "/currentconditions/v1/9000001", "/forecasts/v1/hourly/12hour/9000001", "/forecasts/v1/daily/5day/9000001"), w.wire.paths)
        assertEquals(4, w.used)
        assertEquals("true", w.wire.asked[1].url.queryParameter("details"))
        assertEquals("true", w.wire.asked[2].url.queryParameter("metric"))
        assertEquals("true", w.wire.asked[3].url.queryParameter("details"))

        // Twenty minutes later the conditions are asked again; the hours after thirty, the days after sixty.
        w.time += 21 * 60_000
        assertNull(w.weather.known(centre))
        w.weather.now(place)
        w.weather.hours(place)
        w.weather.days(place)
        assertEquals(5, w.wire.asked.size)
        w.time += 10 * 60_000
        w.weather.hours(place)
        w.weather.days(place)
        assertEquals(6, w.wire.asked.size)
        w.time += 30 * 60_000
        w.weather.days(place)
        assertEquals(7, w.wire.asked.size)
        assertEquals(7, w.used)
    }

    @Test
    fun otherUnitsAreAnotherAnswer() = runBlocking {
        val w = World(Wire())
        val place = w.weather.place(centre)
        assertEquals("C", w.weather.hours(place).first().temperature.unit)
        assertEquals("C", w.weather.now(place).temperature.unit)
        w.imperial = true
        assertEquals("F", w.weather.hours(place).first().temperature.unit)
        assertEquals("false", w.wire.asked.last().url.queryParameter("metric"))
        assertEquals("F", w.weather.now(place).temperature.unit)
        assertEquals("F", w.weather.days(place).days.first().high.unit)
        // Back to the first units within the half hour: what was kept still serves.
        w.imperial = false
        val before = w.wire.asked.size
        assertEquals("C", w.weather.hours(place).first().temperature.unit)
        assertEquals(before, w.wire.asked.size)
    }

    @Test
    fun aRefusalIsNamedAndNotKept() {
        val w = World(Wire())
        val place = runBlocking { w.weather.place(centre) }
        for ((status, named) in listOf(401 to Failure.KeyRefused, 403 to Failure.Forbidden, 429 to Failure.RateLimited, 503 to Failure.ServerError)) {
            w.wire.refuse = status
            assertEquals(named, failure { w.weather.now(place) })
        }
        // Once it answers again, it is asked again.
        w.wire.refuse = null
        assertEquals("Averses", runBlocking { w.weather.now(place) }.text)
        assertEquals(6, w.wire.asked.size)
        // Each request counted, answered or not.
        assertEquals(6, w.used)
    }

    @Test
    fun whereAccuWeatherHasNoPlace() {
        val w = World(Wire(sea = true))
        assertEquals(Failure.NotFound, failure { w.weather.place(LatLon(40.0, -30.0)) })
        assertTrue(w.prefs.all.isEmpty())
    }

    @Test
    fun withoutAKeyNobodyIsAsked() {
        val w = World(Wire(), key = "")
        assertFalse(w.weather.available)
        assertEquals(Failure.NoKey, failure { w.weather.place(centre) })
        assertTrue(w.wire.asked.isEmpty())
        assertEquals(0, w.used)
    }

    @Test
    fun theMonthsAllowanceIsNotLeft() {
        val w = World(Wire())
        assertEquals(15_000, Product.AccuWeather.free)
        w.quota.spend(Product.AccuWeather, 14_250)
        assertEquals(Failure.OverAllowance, failure { w.weather.place(centre) })
        assertTrue(w.wire.asked.isEmpty())
        // Its owner may choose to go on, and pay.
        w.quota.stayFree = false
        assertEquals("Vieux-Port", runBlocking { w.weather.place(centre) }.name)
    }
}
