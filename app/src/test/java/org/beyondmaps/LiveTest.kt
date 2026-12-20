package org.beyondmaps

import org.beyondmaps.data.Http
import org.beyondmaps.data.get
import org.beyondmaps.data.num
import org.beyondmaps.data.str
import org.beyondmaps.live.Accounts
import org.beyondmaps.live.Invitation
import org.beyondmaps.live.LivePosition
import org.beyondmaps.live.Sealed
import org.beyondmaps.live.Sealing
import org.beyondmaps.live.ShareKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The phone must say exactly what the relay and the pages of the site understand: their known answers (web/scripts/vectors.mjs). */
class LiveTest {
    private val known = Http.JSON.parseToJsonElement(File("../web/test/vectors.json").readText())
    private val site = known["invite"]["server"].str!!
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun keysOutOfASecret() {
        // RFC 5869, first case.
        assertArrayEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            Sealing.derive(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("f0f1f2f3f4f5f6f7f8f9"), 42, hex("000102030405060708090a0b0c")),
        )
        val keys = ShareKeys.of(known["secret"].str!!)!!
        assertEquals(known["shareId"].str, keys.id)
        // The link as the site writes it, whatever path its page of a live position has.
        val path = known["link"].str!!.removePrefix(site).substringBefore('#')
        assertEquals(known["link"].str, keys.link("$site/", path))
        assertEquals("$site/#" + known["secret"].str, keys.link(site, "/"))
        assertEquals(known["writeTokenHash"].str, Sealing.mark(known["writeToken"].str!!))
        assertNull(ShareKeys.of("too short"))
    }

    @Test
    fun opensWhatTheRelayKnows() {
        val keys = ShareKeys.of(known["secret"].str!!)!!
        val p = keys.open(Sealed(known["iv"].str!!, known["ct"].str!!))!!
        val said = Http.JSON.parseToJsonElement(known["plaintext"].str!!)
        assertEquals(said["lat"].num!!.toDouble(), p.lat, 1e-9)
        assertEquals(said["seq"].num!!.toLong(), p.seq)
        // Another share cannot open it.
        assertNull(ShareKeys.new().open(Sealed(known["iv"].str!!, known["ct"].str!!)))
    }

    @Test
    fun saysOnlyWhatItKnows() {
        val keys = ShareKeys.new()
        val p = LivePosition(seq = 7, t = 1_797_253_402_000, lat = 46.1178, lon = -0.4292, acc = 4.0, dest = "Gare de Sainte-Lune", eta = 1_797_254_000_000)
        val sealed = keys.seal(p)
        assertEquals(p, keys.open(sealed))
        assertNotEquals("the same twice looks different", sealed.ct, keys.seal(p).ct)
        val text = ShareKeys.JSON.encodeToString(LivePosition.serializer(), p)
        assertFalse(text, "null" in text || "bat" in text)
        assertTrue(text, "\"v\":1" in text)
    }

    @Test
    fun aPasswordIsStretched() {
        // RFC 7914, section 11: PBKDF2-HMAC-SHA256.
        assertArrayEquals(hex("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc"), Sealing.stretch("passwd", "salt".encodeToByteArray(), 1))
        assertArrayEquals(hex("4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56"), Sealing.stretch("Password", "NaCl".encodeToByteArray(), 80_000))
        // An accent typed in one character or in two is the same password.
        assertArrayEquals(Sealing.stretch("\u00e9t\u00e9", ByteArray(16), 10), Sealing.stretch("e\u0301te\u0301", ByteArray(16), 10))
    }

    @Test
    fun invitations() {
        val expected = known["invite"]
        for (text in listOf(expected["link"].str!!, expected["appLink"].str!!, expected["payload"].str!!, " ${expected["link"].str}\n")) {
            val i = Invitation.parse(text)!!
            assertEquals(expected["key"].str, i.key)
            assertEquals(site, i.server)
            assertEquals(expected["name"].str, i.name)
        }
        for (wrong in listOf("", "hello", "$site/live#" + known["secret"].str, expected["link"].str!!.dropLast(9))) assertNull(wrong, Invitation.parse(wrong))
        assertEquals("https://maps.example.org", Invitation.origin("https://Maps.Example.org/"))
        assertEquals("http://localhost:5173", Invitation.origin("http://localhost:5173"))
        for (wrong in listOf("http://maps.example.org", "https://maps.example.org/x", "https://me@maps.example.org", "maps.example.org")) assertNull(wrong, Invitation.origin(wrong))
        // What is typed in the field of the site: the address alone is enough.
        assertEquals("https://maps.example.org", Accounts.address(" Maps.Example.org/ "))
        assertEquals("https://maps.example.org:8443", Accounts.address("https://maps.example.org:8443"))
        for (wrong in listOf("", "maps.example.org/app", "http://maps.example.org", "not an address")) assertNull(wrong, Accounts.address(wrong))
    }
}
