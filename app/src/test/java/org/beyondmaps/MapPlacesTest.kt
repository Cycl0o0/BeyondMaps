package org.beyondmaps

import org.beyondmaps.core.Agreement
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.MapboxPlace
import org.beyondmaps.core.Mercator
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.Surroundings
import org.beyondmaps.core.Tile
import org.beyondmaps.core.VectorTile
import org.beyondmaps.core.folded
import org.beyondmaps.data.MapPlaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The places of HERE's and TomTom's maps, from the tiles made up around the church of Sainte-Lune (PointTest), each once. */
class MapPlacesTest {
    private val point = LatLon(46.11799, -0.42984)

    private fun places(service: Service, name: String): List<Place> {
        val bytes = java.io.File("../testdata/tiles/$name.mvt").readBytes()
        return Surroundings.places(service, VectorTile.read(bytes, setOf("pois", "poi")), Mercator.tile(point, 17), "fr")
    }

    private val here = places(Service.Here, "here")
    private val tomtom = places(Service.TomTom, "tomtom")
    private val merged = MapPlaces.merge(mapOf(Service.Here to here, Service.TomTom to tomtom))

    @Test
    fun theTilesHoldNamedPlacesWhereTheyAre() {
        assertTrue("${here.size}", here.size >= 10)
        assertTrue("${tomtom.size}", tomtom.size >= 10)
        val all = here + tomtom
        // A tile of zoom 17 is some 220 m wide here.
        assertTrue(all.all { Geodesy.quick(it.position, point) < 400 })
        assertTrue(all.all { it.kind in Surroundings.SHOWN && it.name.isNotBlank() })
        assertTrue(here.all { it.service == Service.Here } && tomtom.all { it.service == Service.TomTom })
    }

    @Test
    fun aPlaceBothKnowIsThereOnce() {
        assertTrue(merged.any { it.services.size == 2 })
        assertTrue(merged.size < here.size + tomtom.size)
        // No place stays twice under the same name a few steps apart.
        for (a in merged) for (b in merged) if (a !== b && a.best.name == b.best.name) assertTrue(a.best.name, Geodesy.quick(a.best.position, b.best.position) > 30)
        // Those both know go first when there is no room for all.
        val both = merged.first { it.services.size == 2 }
        merged.firstOrNull { it.services.size == 1 && it.best.kind == both.best.kind }?.let { one -> assertTrue(MapPlaces.rank(both) > MapPlaces.rank(one)) }
    }

    @Test
    fun whatMapboxDrawsIsLeftToIt() {
        val f = merged.first()
        assertTrue(MapPlaces.without(listOf(f), listOf(f.best.name to f.best.position), 17.0).isEmpty())
        // Another name in its room: at zoom 17, 20 m away; up close, there is room for both.
        val beside = Geodesy.destination(f.best.position, 90.0, 20.0)
        assertTrue(MapPlaces.without(listOf(f), listOf("Tout autre chose" to beside), 17.0).isEmpty())
        assertEquals(1, MapPlaces.without(listOf(f), listOf("Tout autre chose" to beside), 20.0).size)
        assertEquals(1, MapPlaces.without(listOf(f), listOf(f.best.name to Geodesy.destination(f.best.position, 0.0, 300.0)), 17.0).size)
    }

    @Test
    fun onlyFromAStreetsScale() {
        val street = MapPlaces.tilesOf(Bounds(46.1167, -0.4317, 46.1192, -0.4277))!!
        assertTrue(street.size in 1..4 && street.all { it.z == 16 })
        assertNull(MapPlaces.tilesOf(Bounds(46.08, -0.50, 46.16, -0.35)))
    }

    /** The places the four services give around two streets of Sainte-Lune, one of shops and a quiet one: tiles of zoom 16, made up in the format of each. */
    private fun bytes(name: String) = java.io.File("../testdata/tiles/$name.mvt").readBytes()

    private fun around(name: String, at: LatLon): Map<Service, List<Place>> {
        val t = Mercator.tile(at, 16)
        return listOf(Service.Here to "here", Service.TomTom to "tomtom", Service.Esri to "esri").associate { (s, file) ->
            s to MapPlaces.read(s, bytes("$name-$file"), Tile(16, t.x, t.y), "fr")
        }
    }

    private fun mapboxAround(name: String, at: LatLon) = Mercator.tile(at, 16).let { t -> MapPlaces.readMapbox(bytes("$name-mapbox"), Tile(16, t.x, t.y), "fr") }

    private val shops = around("cometes", LatLon(46.12475, -0.43167))
    private val quiet = around("noctiluques", LatLon(46.12855, -0.43214))
    private val shopsMapbox = mapboxAround("cometes", LatLon(46.12475, -0.43167))
    private val quietMapbox = mapboxAround("noctiluques", LatLon(46.12855, -0.43214))

    @Test
    fun esriGivesFoursquaresPlacesWithTheirKinds() {
        val esri = shops.getValue(Service.Esri)
        assertTrue("${esri.size}", esri.size > 50)
        assertEquals(Kind.Bakery, esri.first { it.name == "Au Croissant de Lune cours des Trois-Comètes" }.kind)
        assertEquals(Kind.Pharmacy, esri.first { it.name == "Pharmacie des Trois-Comètes" }.kind)
        assertEquals(Kind.Food, esri.first { it.name == "Le Nadir" }.kind)
        // Stops are left to Mapbox's map, and a car rental is no sport.
        assertTrue(quiet.getValue(Service.Esri).none { it.name.startsWith("Orbite") || it.name.startsWith("Station Noctiluques") })
        assertEquals(Kind.Grocery, Kind.of("food_and_drinks_shop"))
        assertEquals(Kind.Place, Kind.of("transport hub"))
    }

    @Test
    fun oneShopUnderThreeServicesIsOnePlace() {
        val merged = MapPlaces.merge(shops)
        val bakery = merged.single { f -> f.by.values.any { it.name == "Au Croissant de Lune cours des Trois-Comètes" } }
        assertEquals(setOf(Service.Here, Service.TomTom, Service.Esri), bakery.by.keys)
        // TomTom lists the café twice, the second time as « L'Heure Bleue Café ».
        assertEquals(1, merged.count { f -> f.by.values.any { it.name.startsWith("L'Heure Bleue") } })
    }

    @Test
    fun aPlaceMapboxKnowsIsOnceAndUnderItsName() {
        // « Tacos comète » on Mapbox's map; « Tac'Oz Comète Vieux-Port » for HERE, « Tac'Oz Comète Sainte-Lune Vieux-Port » for TomTom.
        val merged = MapPlaces.merge(shops)
        assertEquals(1, merged.count { f -> f.by.values.any { it.name.startsWith("Tac'Oz") } })
        // « Résidence Séléné Sainte-Lune » on Mapbox's map; « Séléné » for HERE, « Sarl Séléné » for TomTom.
        val homes = MapPlaces.merge(quiet)
        val ours = ArrayList<Double>()
        for (zoom in listOf(16.6, 17.2, 17.8, 18.4, 19.0, 19.8)) {
            val shown = MapPlaces.shown(merged, shopsMapbox, zoom)
            assertTrue("$zoom", shown.none { it.best.name.startsWith("Tac'Oz") })
            shown.firstOrNull { f -> f.by.values.any { it.name.startsWith("Tac'Oz") } }?.let { assertEquals("Tacos comète", it.best.name); ours += zoom }
            val near = MapPlaces.shown(homes, quietMapbox, zoom)
            assertTrue("$zoom", near.none { "selene" in it.best.name.folded() && it.best.name != "Résidence Séléné Sainte-Lune" })
        }
        // Mapbox leaves it out where the theatre's name takes its room: there it is ours to show, under Mapbox's name.
        assertEquals(listOf(17.2), ours)
        // Up close Mapbox has room for it, and writes it itself.
        assertTrue(MapPlaces.shown(merged, shopsMapbox, 19.8).none { f -> f.by.values.any { it.name.startsWith("Tac'Oz") } })
        // What it does not know is shown where there is room: more up close.
        val far = MapPlaces.shown(merged, shopsMapbox, 16.6).size
        val close = MapPlaces.shown(merged, shopsMapbox, 19.0).size
        assertTrue("$far then $close of ${merged.size}", far in 1 until close && close in 5 until merged.size)
    }

    @Test
    fun theNamesMapboxWritesKeepTheirRoom() {
        val f = MapPlaces.merge(shops).first { it.best.name == "Maison Cassiopée" }
        val near = MapboxPlace(listOf("Tout autre chose"), Geodesy.destination(f.best.position, 90.0, 5.0), 1, 16, "food_and_drink")
        assertTrue(MapPlaces.shown(listOf(f), listOf(near), 17.0).isEmpty())
        assertEquals(1, MapPlaces.shown(listOf(f), listOf(near.copy(position = Geodesy.destination(f.best.position, 90.0, 300.0))), 17.0).size)
        // One it would not write at this zoom leaves the room: Standard writes a place to eat of rank 6 only from zoom 18.
        assertEquals(1, MapPlaces.shown(listOf(f), listOf(near.copy(rank = 6)), 17.0).size)
        assertTrue(MapPlaces.shown(listOf(f), listOf(near.copy(rank = 6)), 18.0).isEmpty())
        assertTrue(MapPlaces.drawable(near.copy(rank = 5), 17.0) && !MapPlaces.drawable(near.copy(rank = 6), 17.9))
    }

    @Test
    fun namesWrittenOtherwiseAreAlike() {
        assertEquals(1.0, Agreement.similarity("Tacos comète", "Tac'Oz Comète Vieux-Port"), 0.0)
        assertEquals(1.0, Agreement.similarity("Résidence Séléné Sainte-Lune", "Séléné"), 0.0)
        assertEquals(1.0, Agreement.similarity("Lunaburger Sainte-Lune Noctiluques", "Luna Burger"), 0.0)
        assertEquals(1.0, Agreement.similarity("Les trois comètes", "Épicerie Les 3 Comètes"), 0.0)
        assertTrue(Agreement.similarity("Luna Pizza", "Le four à pizza") < 0.6)
        assertTrue(Agreement.similarity("Le Petit Zénith", "Le Noctambule") < 0.6)
        assertTrue(Agreement.similarity("Tacos comète", "Tacos Food Market") < 0.6)
    }

    @Test
    fun wordsAreReadAsKinds() {
        assertEquals(Kind.Food, Kind.of("restaurant"))
        assertEquals(Kind.Shop, Kind.of("clothes"))
        assertEquals(Kind.Shop, Kind.of("clothing_shop"))
        assertEquals(Kind.Health, Kind.of("clinic"))
        assertEquals(Kind.Place, Kind.of("barber"))
        assertEquals(Kind.Place, Kind.of("estate_agent"))
        assertEquals(Kind.Place, Kind.of("bicycle_rental"))
    }
}
