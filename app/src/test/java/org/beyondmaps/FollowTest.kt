package org.beyondmaps

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.beyondmaps.core.Address
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Place
import org.beyondmaps.data.Http
import org.beyondmaps.data.Role
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.SavedPlaces
import org.beyondmaps.data.get
import org.beyondmaps.data.num
import org.beyondmaps.data.str
import org.beyondmaps.live.Accounts
import org.beyondmaps.live.Presence
import org.beyondmaps.live.Sealed
import org.beyondmaps.live.Sealing
import org.beyondmaps.live.pause
import org.beyondmaps.location.Fix
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The position put into words, the places kept in step with the web, and the password they share. */
class FollowTest {
    private val start = LatLon(46.1212, -0.4200)
    private val home = SavedPlace(id = "h", name = "Maison", position = LatLon(46.1172, -0.4209), kind = Kind.Address, role = Role.Home)

    /** A phone whose clock is told, one position after the other. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private inner class Phone(places: List<SavedPlace> = emptyList(), read: Boolean = true) {
        var now = 1_797_500_000_000
        val asked = ArrayList<LatLon>()
        private val up = now
        val presence = Presence(Memory(), TestScope(UnconfinedTestDispatcher()), MutableStateFlow(places), { read }, { at -> asked += at; Place("Rue", at, Kind.Address, null, address = Address(line = "${asked.size} Rue Neuve", city = "Sainte-Lune", postcode = "96100")) }, { now }, { now - up })

        fun at(p: LatLon, after: Long, accuracy: Double = 5.0, speed: Double? = null) = apply {
            now += after
            presence.take(Fix(p, accuracy, speed, null, 8.0, null, "fused", now - up))
        }

        val here get() = presence.here.value!!
    }

    private fun LatLon.north(meters: Double) = LatLon(lat + meters / 111_195, lon)

    @Test
    fun stayingAndLeaving() {
        val phone = Phone().at(start, 0)
        assertNull("just arrived", phone.here.still)
        repeat(4) { phone.at(start.north(10.0 * (it % 2)), 60_000) }
        assertEquals("since they came", 1_797_500_000_000, phone.here.still)
        // A rough position at rest confirms the good one, and does not replace it.
        phone.at(start.north(40.0), 60_000, accuracy = 80.0)
        assertEquals(5.0, phone.here.fix.accuracyM)
        assertNotNull(phone.here.still)
        phone.at(start.north(150.0), 20_000, speed = 1.4)
        assertNull("on the way", phone.here.still)
        assertEquals(1.4, phone.here.speed!!, 0.0)
    }

    @Test
    fun ownPlacesHaveTheirName() {
        val phone = Phone(listOf(home)).at(home.position.north(30.0), 0)
        assertEquals("Maison", phone.here.title)
        assertEquals("1 Rue Neuve", phone.here.under)
        phone.at(home.position.north(200.0), 30_000, speed = 1.3)
        assertEquals("2 Rue Neuve", phone.here.title)
        assertEquals("96100 Sainte-Lune", phone.here.under)
    }

    @Test
    fun addressesAreAskedSparingly() {
        assertTrue(Phone(read = false).at(start, 0).asked.isEmpty())
        val phone = Phone().at(start, 0)
        repeat(20) { phone.at(start.north(it % 3.0), 10_000) }
        assertEquals("at rest, once", 1, phone.asked.size)
        // A kilometer at 50 km/h.
        repeat(24) { phone.at(start.north(42.0 * (it + 1)), 3_000, speed = 14.0) }
        assertTrue("${phone.asked.size} asked on the road", phone.asked.size in 3..7)
        val lost = Phone().at(start, 0, accuracy = 900.0)
        assertTrue("too vague for a street", lost.asked.isEmpty())
    }

    @Test
    fun sendsSeldomWhenNobodyLooks() {
        assertTrue(pause(watched = true, moving = true) < pause(watched = false, moving = true))
        assertTrue("the page shows two minutes as live", pause(watched = false, moving = false) < 120_000)
        assertTrue("one's own page runs all day", pause(watched = false, moving = false, own = true) > 200_000)
        assertEquals(pause(watched = true, moving = true), pause(watched = true, moving = true, own = true))
    }

    @Test
    fun placesChangedApartAreMerged() {
        val day = 24L * 3_600_000
        val now = 1_797_500_000_000
        fun p(id: String, name: String, at: Long, role: Role = Role.Favorite, deleted: Boolean = false) = SavedPlace(id, name, start, Kind.Place, role, null, 1_797_000_000, at, deleted)
        val phone = listOf(p("a", "Café", now - 5), p("b", "Old name", now - 9), p("h1", "Home", now - 50, Role.Home), p("gone", "Gone", now - 100 * day, deleted = true))
        val web = listOf(p("a", "Café", now - 8), p("b", "New name", now - 2), p("c", "Museum", now - 1), p("h2", "Home 2", now - 10, Role.Home), p("a2", "Removed there", now - 3, deleted = true))
        val merged = SavedPlaces.merge(phone, web, now).associateBy { it.id }
        assertEquals("New name", merged["b"]!!.name)
        assertEquals(setOf("a", "b", "c", "h2"), merged.values.filterNot { it.deleted }.map { it.id }.toSet())
        assertTrue("one home only", merged["h1"]!!.deleted)
        assertNull("forgotten after a season", merged["gone"])
        assertEquals("the same either way round", merged.values.toSet(), SavedPlaces.merge(web, phone, now).toSet())
    }

    /** The site's own known answers: a password typed here must open what was sealed there. */
    @Test
    fun thePasswordOpensTheVaultOfTheSite() {
        val known = Http.JSON.parseToJsonElement(File("../web/test/vectors.json").readText())
        val a = known["account"]
        val root = Sealing.stretch(a["typed"].str!!, Sealing.read(a["salt"].str!!)!!, a["iterations"].num!!.toInt())
        assertEquals(a["root"].str, Sealing.write(root))
        val proof = Sealing.write(Sealing.derive(root, Accounts.PROOF))
        assertEquals(a["proof"].str, proof)
        assertEquals(a["proofHash"].str, Sealing.mark(proof))
        val key = Sealing.derive(root, Accounts.VAULT)
        assertEquals(a["vaultKey"].str, Sealing.write(key))
        val v = known["vault"]
        assertArrayEquals(v["plaintext"].str!!.encodeToByteArray(), Sealing.open(key, v["aad"].str!!, Sealed(v["iv"].str!!, v["ct"].str!!)))
        assertNull("another item", Sealing.open(key, "beyondmaps/v1/vault/phone", Sealed(v["iv"].str!!, v["ct"].str!!)))
    }
}
