package org.beyondmaps

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Http
import org.beyondmaps.data.MapView
import org.beyondmaps.data.ServiceException
import org.beyondmaps.map.BaseStyles
import org.beyondmaps.map.Keys
import org.beyondmaps.map.Lack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.FileNotFoundException

class BaseStylesTest {
    private val keys = Keys(mapbox = "", here = "k-here", tomtom = "", esri = "")
    private val tiles = "https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv"

    /** A style in the shape of HERE's, cut down to what the app changes in it. */
    private fun style(tiles: String) = """
        {"version":8,"name":"HERE Berlin","glyphs":"https://assets.vector.hereapi.com/fonts/{fontstack}/{range}.pbf",
         "sources":{"omv":{"type":"vector","tiles":["$tiles"]}},
         "layers":[{"id":"road-label","type":"symbol","source":"omv","layout":{"text-field":["get","name:en"]}}]}
    """.trimIndent()

    private fun styles(asset: (String) -> String) = BaseStyles(Http(), keys, { "fr" }, asset)

    @Test
    fun theStyleOfHereIsReadFromTheBuildWithItsKeyAndTheAppsLetters() = runBlocking {
        val asked = ArrayList<String>()
        val styles = styles { name -> asked += name; style("$tiles?apikey={key}") }
        val day = Http.JSON.parseToJsonElement(styles.json(BaseMap.Here, MapView.Explore, dark = false)).jsonObject
        assertEquals("$tiles?apikey=k-here", day["sources"]!!.jsonObject["omv"]!!.jsonObject["tiles"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("asset://here/fonts/{fontstack}/{range}.pbf", day["glyphs"]!!.jsonPrimitive.content)
        assertEquals("name:fr", day["layers"]!!.jsonArray[0].jsonObject["layout"]!!.jsonObject["text-field"]!!.jsonArray[1].jsonPrimitive.content)
        styles.json(BaseMap.Here, MapView.Explore, dark = true)
        assertEquals(listOf("here/berlin-day.json", "here/berlin-night.json"), asked)
    }

    @Test
    fun tilesThatComeWithoutAKeyAreGivenOne() = runBlocking {
        val style = Http.JSON.parseToJsonElement(styles { style(tiles) }.json(BaseMap.Here, MapView.Explore, dark = false)).jsonObject
        assertEquals("$tiles?apikey=k-here", style["sources"]!!.jsonObject["omv"]!!.jsonObject["tiles"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test
    fun aBuildWithoutTheStyleOfHereHasNoHereMapAndSaysWhy() = runBlocking {
        val without = styles { name -> throw FileNotFoundException(name) }
        assertEquals(Lack.Style, without.lack(BaseMap.Here))
        assertFalse(without.available(BaseMap.Here))
        try {
            without.json(BaseMap.Here, MapView.Explore, dark = false)
            fail("a style that is not there was read")
        } catch (e: ServiceException) {
            assertEquals(Failure.NotFound, e.failure)
        }

        val with = styles { style(tiles) }
        assertNull(with.lack(BaseMap.Here))
        assertTrue(with.available(BaseMap.Here))
        assertEquals(Lack.Key, with.lack(BaseMap.Mapbox))
        assertEquals(Lack.Key, with.lack(BaseMap.TomTom))
    }
}
