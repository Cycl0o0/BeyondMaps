package org.beyondmaps

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Http
import org.beyondmaps.data.MapPlaces
import org.beyondmaps.data.MapView
import org.beyondmaps.data.PointLookup
import org.beyondmaps.data.Quota
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Terrain
import org.beyondmaps.map.BaseStyles
import org.beyondmaps.map.Keys
import org.beyondmaps.map.Lack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/** The base maps a build offers (`maps` in local.properties), and what follows from them. */
class OfferedMapsTest {
    private val every = Keys(mapbox = "pk.x", here = "k-here", tomtom = "k-tomtom", esri = "k-esri")
    private val tiles = "https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv"
    private val middle = LatLon(46.11799, -0.42984)

    /** A style in the shape of HERE's, cut down to what the app changes in it. */
    private fun style(tiles: String) = """
        {"version":8,"name":"HERE Berlin","glyphs":"https://assets.vector.hereapi.com/fonts/{fontstack}/{range}.pbf",
         "sources":{"omv":{"type":"vector","tiles":["$tiles"]}},
         "layers":[{"id":"road-label","type":"symbol","source":"omv","layout":{"text-field":["get","name:en"]}}]}
    """.trimIndent()

    private fun styles(keys: Keys, offered: List<BaseMap> = BaseMap.entries) = BaseStyles(Http(), keys, { "fr" }, { style(tiles) }, offered)

    @Test
    fun aBuildDrawsOnlyTheMapsItOffers() {
        val styles = styles(every, listOf(BaseMap.Here, BaseMap.TomTom))
        assertFalse(styles.available(BaseMap.Mapbox))
        assertFalse(styles.available(BaseMap.Esri))
        assertTrue(styles.available(BaseMap.Here))
        // One chosen before, which this build no longer offers, gives way to the first it does.
        assertEquals(BaseMap.Here, styles.shown(BaseMap.Mapbox))
        assertEquals(BaseMap.Here, styles.shown(BaseMap.Esri))
        assertEquals(BaseMap.TomTom, styles.shown(BaseMap.TomTom))
        assertFalse(styles.none)
    }

    @Test
    fun aMapWithoutAKeyGivesWayToTheFirstThatHasOne() {
        val styles = styles(Keys(mapbox = "pk.x", here = "", tomtom = "k-tomtom", esri = "k-esri"), listOf(BaseMap.Here, BaseMap.TomTom, BaseMap.Esri, BaseMap.Mapbox))
        assertEquals(Lack.Key, styles.lack(BaseMap.Here))
        assertEquals(BaseMap.TomTom, styles.shown(BaseMap.Here))
        assertEquals(BaseMap.Esri, styles.shown(BaseMap.Esri))
        // In the order the build names them.
        assertEquals(BaseMap.Esri, styles(Keys("pk.x", "", "k-tomtom", "k-esri"), listOf(BaseMap.Esri, BaseMap.Mapbox, BaseMap.TomTom)).shown(BaseMap.Here))
    }

    /** Mapbox's SDK draws them all, and makes no map without Mapbox's token: the app asks it for none. */
    @Test
    fun withoutMapboxsTokenNoMapIsDrawnWhateverTheOtherKeys() {
        val styles = styles(Keys(mapbox = "", here = "k-here", tomtom = "k-tomtom", esri = "k-esri"))
        assertFalse(styles.starts)
        assertEquals(Lack.Key, styles.lack(BaseMap.Mapbox))
        for (base in listOf(BaseMap.Here, BaseMap.TomTom, BaseMap.Esri)) {
            assertEquals(Lack.Token, styles.lack(base))
            assertFalse(styles.available(base))
        }
        assertTrue(styles.none)
        assertEquals(BaseMap.Mapbox, styles.shown(BaseMap.TomTom))
        // In a build that does not offer Mapbox's own map either: the token is for the software, not for that map.
        assertTrue(styles(Keys("", "k-here", "", ""), listOf(BaseMap.Here)).none)
        assertFalse(styles(Keys("pk.x", "k-here", "", ""), listOf(BaseMap.Here)).none)
        // With it, each has what it takes again.
        assertTrue(styles(every).starts)
        for (base in BaseMap.entries) assertNull(styles(every).lack(base))
    }

    /** What the SDK says when Mapbox turns a token down, as the phone logged it, and what it says of other troubles. */
    @Test
    fun aStyleMapboxRefusesIsToldFromOneThatDidNotCome() {
        assertTrue(org.beyondmaps.map.MapController.refusal("""Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 403. {"message":"Forbidden"}"""))
        assertTrue(org.beyondmaps.map.MapController.refusal("Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 401. {\"message\":\"Not Authorized - Invalid Token\"}"))
        assertFalse(org.beyondmaps.map.MapController.refusal("Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 404."))
        assertFalse(org.beyondmaps.map.MapController.refusal("Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 4031."))
        assertFalse(org.beyondmaps.map.MapController.refusal("Failed to load style: Unable to resolve host"))
    }

    @Test
    fun withNoKeyForAnyMapTheAppKnowsItHasNoneToDraw() {
        val styles = styles(Keys("", "", "", ""))
        assertTrue(styles.none)
        assertFalse(styles.starts)
        assertEquals(BaseMap.Mapbox, styles.shown(BaseMap.Here))
        // A key for a map the build does not offer draws nothing either.
        assertTrue(styles(Keys("", "k-here", "", ""), listOf(BaseMap.Mapbox)).none)
    }

    @Test
    fun withoutTheStyleInTheBuildHereIsAskedForItOnceAndItIsKeptWithoutTheKey() = runBlocking {
        val dir = Files.createTempDirectory("styles").toFile()
        try {
            val wire = Unsent { 200 to style("$tiles?apikey=k-here") }
            fun styles() = BaseStyles(wire.http(), every, { "fr" }, { name -> throw FileNotFoundException(name) }, kept = dir)
            assertNull(styles().lack(BaseMap.Here))
            val day = Http.JSON.parseToJsonElement(styles().json(BaseMap.Here, MapView.Explore, dark = false)).jsonObject
            assertEquals("$tiles?apikey=k-here", day["sources"]!!.jsonObject["omv"]!!.jsonObject["tiles"]!!.jsonArray[0].jsonPrimitive.content)
            assertEquals("asset://here/fonts/{fontstack}/{range}.pbf", day["glyphs"]!!.jsonPrimitive.content)
            val asked = wire.asked.single().url
            assertEquals("assets.vector.hereapi.com/styles/berlin/day/mapbox/tilezen", asked.host + asked.encodedPath)
            assertEquals("k-here", asked.queryParameter("apikey"))
            val kept = File(dir, "here/berlin-day.json").readText()
            assertTrue(kept, "apikey={key}" in kept)
            assertFalse(kept, "k-here" in kept)
            // The next time the app starts, the style is on the phone.
            styles().json(BaseMap.Here, MapView.Explore, dark = false)
            assertEquals(1, wire.asked.size)
            // By night it is another one.
            styles().json(BaseMap.Here, MapView.Explore, dark = true)
            assertEquals("/styles/berlin/night/mapbox/tilezen", wire.asked.last().url.encodedPath)
            assertEquals(2, wire.asked.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aKeyHereRefusesForItsStyleLeavesNothingOnThePhone() = runBlocking {
        val dir = Files.createTempDirectory("styles").toFile()
        try {
            val styles = BaseStyles(Unsent { 401 to """{"error":"Unauthorized"}""" }.http(), every, { "fr" }, { name -> throw FileNotFoundException(name) }, kept = dir)
            try {
                styles.json(BaseMap.Here, MapView.Explore, dark = false)
                fail("a style HERE did not give was drawn")
            } catch (e: ServiceException) {
                assertEquals(Failure.KeyRefused, e.failure)
            }
            assertFalse(File(dir, "here/berlin-day.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    // The maps a build offers are those it draws. What the other makers know of the places is another matter: it is read
    // in the tiles of their maps wherever there is a key of theirs, and neither class below is told what is offered.

    @Test
    fun thePlacesOfTheOtherMakersAreReadWhereverTheyHaveAKey() = runBlocking {
        val area = Geodesy.boundsAround(middle, 150.0)
        val wire = Unsent()
        val every = MapPlaces(wire.http(), Quota(null), "pk.x", "k-here", "k-tomtom", "k-esri", { "fr" }, null)
        assertTrue(every.possible)
        every.within(area)
        assertEquals(setOf("api.mapbox.com", "vector.hereapi.com", "api.tomtom.com", "basemaps-api.arcgis.com"), wire.asked.map { it.url.host }.toSet())
        wire.asked.clear()
        val one = MapPlaces(wire.http(), Quota(null), "pk.x", "", "", "k-esri", { "fr" }, null)
        assertTrue(one.possible)
        one.within(area)
        assertEquals(setOf("api.mapbox.com", "basemaps-api.arcgis.com"), wire.asked.map { it.url.host }.toSet())
        // With no one else's to add, not even Mapbox's own are read: they are only to leave them to its map.
        wire.asked.clear()
        val alone = MapPlaces(wire.http(), Quota(null), "pk.x", "", "", "", { "fr" }, null)
        assertFalse(alone.possible)
        alone.within(area)
        assertEquals(emptyList<String>(), wire.asked.map { it.url.host })
    }

    @Test
    fun aPointIsLookedAtInTheTilesOfEveryMakerWithAKey() = runBlocking {
        val wire = Unsent()
        val http = wire.http()
        val quota = Quota(null)
        PointLookup(http, quota, "pk.x", "k-here", "", "k-esri", Terrain(http, quota, "k-esri"), { "fr" }).at(middle).collect { }
        // What is around in the tiles of each map, and how high: in HERE's tiles of heights, and by Esri's own service.
        assertEquals(setOf("api.mapbox.com", "vector.hereapi.com", "maps.hereapi.com", "basemaps-api.arcgis.com", "elevation-api.arcgis.com"), wire.asked.map { it.url.host }.toSet())
        wire.asked.clear()
        PointLookup(http, quota, "pk.x", "", "k-tomtom", "", Terrain(http, quota, ""), { "fr" }).at(LatLon(46.1245, -0.4215)).collect { }
        assertEquals(setOf("api.mapbox.com", "api.tomtom.com"), wire.asked.map { it.url.host }.toSet())
        assertEquals(setOf("tilequery", "vector", "hillshade"), wire.asked.map { r -> listOf("tilequery", "vector", "hillshade").first { it in r.url.encodedPath } }.toSet())
    }
}
