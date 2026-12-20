package org.beyondmaps

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okio.Buffer
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.*
import org.beyondmaps.live.Agreed
import org.beyondmaps.live.Joining
import org.beyondmaps.live.PairCode
import org.beyondmaps.live.Paired
import org.beyondmaps.live.Pairing
import org.beyondmaps.live.Pairings
import org.beyondmaps.live.Relay
import org.beyondmaps.live.Sealed
import org.beyondmaps.live.Sealing
import org.beyondmaps.live.Sending
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec

/**
 * A browser and this phone, brought together by a code (web/CONTRACT.md, "A browser and a phone"). The phone must end
 * with what the page of the site ends with: its known answers (web/scripts/vectors.mjs) are held against the phone's own
 * working out, and the rest is played against a site that keeps what it is given, with nothing sent.
 *
 * What the phone asks of that site is written in testdata/pairing.json, one request of each kind, and the tests of the
 * web version put each of them to the real site (web/test/open/pairing.test.ts): neither side changes alone. To write
 * the file again after the phone changed what it asks:
 * ./gradlew :app:testDebugUnitTest --tests '*PairingTest*' -Dpairing.write=true
 */
class PairingTest {
    private val known = Http.JSON.parseToJsonElement(File("../web/test/vectors.json").readText())["pairing"]
    private val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
    private val link = known["link"].str!!
    private val code = Sealing.read(known["code"].str!!)!!

    private fun bytes(of: JsonElement?) = Sealing.read(of.str!!)!!
    private fun half(d: JsonElement?): PrivateKey = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, bytes(d)), curve))
    private fun whole(key: ByteArray) = ECPoint(BigInteger(1, key.copyOfRange(1, 33)), BigInteger(1, key.copyOfRange(33, 65)))

    @Test
    fun theCodeIsAPointOfTheCurve() {
        val point = Pairing.point(code)!!
        assertEquals(BigInteger(1, bytes(known["browser"]["x"])), point.affineX)
        assertEquals(BigInteger(1, bytes(known["browser"]["y"])), point.affineY)
        // The other point with the same x is the one the other first byte names.
        val p = (curve.curve.field as ECFieldFp).p
        val other = Pairing.point(byteArrayOf((code[0].toInt() xor 1).toByte()) + code.copyOfRange(1, 33))!!
        assertEquals(p - point.affineY, other.affineY)
        assertArrayEquals(bytes(known["phone"]["key"]), Pairing.whole(whole(bytes(known["phone"]["key"]))))

        var none = 0
        for (x in 1..60) {
            val found = Pairing.point(byteArrayOf(2) + ByteArray(31) + byteArrayOf(x.toByte()))
            if (found == null) none++ else {
                assertEquals((found.affineX.pow(3) + curve.curve.a * found.affineX + curve.curve.b).mod(p), (found.affineY * found.affineY).mod(p))
                assertFalse(found.affineY.testBit(0))
            }
        }
        // About one x in two is on the curve.
        assertTrue(none in 15..45)
        assertNull(Pairing.point(code.copyOf(32)))
        assertNull(Pairing.point(byteArrayOf(4) + code.copyOfRange(1, 33)))
        assertNull(Pairing.point(byteArrayOf(2) + ByteArray(32) { 0xff.toByte() }))
    }

    @Test
    fun bothEndWithTheSameKeyAndDigits() {
        val phoneKey = bytes(known["phone"]["key"])
        val phone = Pairing.agree(half(known["phone"]["d"]), code, phoneKey)!!
        assertEquals(known["key"].str, Sealing.write(phone.key))
        assertEquals(known["check"].str, phone.check)
        val browser = Pairing.agree(half(known["browser"]["d"]), whole(phoneKey), code, phoneKey)
        assertEquals(known["key"].str, Sealing.write(browser.key))
        assertEquals(known["check"].str, browser.check)
        assertEquals(known["id"].str, Pairing.id(code))
        assertEquals(known["hello"]["aad"].str, Pairing.about(Pairing.id(code), "hello"))
        assertEquals(known["sent"]["aad"].str, Pairing.about(Pairing.id(code), "sent"))
    }

    @Test
    fun sealsAndOpensWhatThePageDoes() {
        val key = bytes(known["key"])
        val hello = known["hello"]
        assertEquals(hello["ct"].str, Sealing.seal(key, hello["aad"].str!!, hello["plaintext"].str!!.encodeToByteArray(), bytes(hello["iv"])).ct)
        for (name in listOf("sent", "way")) {
            val v = known[name]
            val plain = Sealing.open(key, v["aad"].str!!, Sealed(v["iv"].str!!, v["ct"].str!!))!!.decodeToString()
            assertEquals(v["plaintext"].str, plain)
        }
        val cafe = Sending.Place("Café des Sélénites", LatLon(46.11799, -0.42984))
        assertEquals(1766230000000 to cafe, Sending.read(known["sent"]["plaintext"].str!!))
        assertEquals(1766230060000 to Sending.Way(TravelMode.Walk, Sending.Place("Gare de Sainte-Lune", LatLon(46.1212, -0.4257)), cafe), Sending.read(known["way"]["plaintext"].str!!))
        // Sealed for one thing, it does not open as another.
        assertNull(Sealing.open(key, Pairing.about(known["id"].str!!, "places"), Sealed(known["sent"]["iv"].str!!, known["sent"]["ct"].str!!)))
    }

    @Test
    fun readsACodeAndNothingElse() {
        val read = PairCode.parse(" $link\n")!!
        assertEquals("https://open.example.org", read.server)
        assertEquals("open.example.org", read.host)
        assertEquals(known["id"].str, read.id)
        assertArrayEquals(code, read.code)
        assertEquals("http://localhost:5173", PairCode.parse("http://localhost:5173/#pair:${known["code"].str}")!!.server)

        val text = known["code"].str!!
        for (bad in listOf(
            "", text, "https://open.example.org/", "https://open.example.org/#pair:", "https://open.example.org/#pair:${text.dropLast(1)}", "https://open.example.org/#pair:${text}A",
            "http://open.example.org/#pair:$text", "https://open.example.org/join#pair:$text", "https://open.example.org/?x=1#pair:$text", "https://user@open.example.org/#pair:$text",
            "ftp://open.example.org/#pair:$text", "#pair:$text", "https://open.example.org/#pair:${text.replace('-', '+')}",
            // Forty-four letters that are no point of the curve: a first byte that names none, then an x that has none.
            "https://open.example.org/#pair:B${text.drop(1)}", "https://open.example.org/#pair:Av${"_".repeat(42)}8",
            "https://maps.example.org/join#k=abc", "geo:46.1,-0.4",
        )) assertNull(bad, PairCode.parse(bad))
    }

    @Test
    fun readsOnlyTheSendingsItKnows() {
        fun read(text: String) = Sending.read(text)?.second
        val to = """"to":{"n":"Mairie","p":[46.12,-0.42]}"""
        assertEquals(Sending.Place("Mairie", LatLon(46.12, -0.42)), read("""{"v":1,"at":5,"k":"place","n":"  Mairie ","p":[46.12,-0.42]}"""))
        assertEquals(Sending.Way(TravelMode.Transit, null, Sending.Place("Mairie", LatLon(46.12, -0.42))), read("""{"v":1,"at":5,"k":"route","m":"transit",$to}"""))
        assertEquals(TravelMode.Cycle, (read("""{"v":1,"at":5,"k":"route","m":"cycle",$to}""") as Sending.Way).mode)
        assertEquals(TravelMode.Drive, (read("""{"v":1,"at":5,"k":"route","m":"drive",$to,"more":true}""") as Sending.Way).mode)
        assertEquals(200, (read("""{"v":1,"at":5,"k":"place","n":"${"a".repeat(900)}","p":[1,2]}""") as Sending.Place).name.length)
        for (bad in listOf(
            "", "[]", "null", "{", """{"v":2,"at":5,"k":"place","n":"Mairie","p":[46.12,-0.42]}""", """{"at":5,"k":"place","n":"Mairie","p":[46.12,-0.42]}""",
            """{"v":1,"k":"place","n":"Mairie","p":[46.12,-0.42]}""", """{"v":1,"at":0,"k":"place","n":"Mairie","p":[46.12,-0.42]}""", """{"v":1,"at":true,"k":"place","n":"Mairie","p":[46.12,-0.42]}""",
            """{"v":1,"at":5,"k":"spot","n":"Mairie","p":[46.12,-0.42]}""", """{"v":1,"at":5,"k":"place","p":[46.12,-0.42]}""", """{"v":1,"at":5,"k":"place","n":"  ","p":[46.12,-0.42]}""",
            """{"v":1,"at":5,"k":"place","n":"Mairie","p":[146.12,-0.42]}""", """{"v":1,"at":5,"k":"place","n":"Mairie","p":[46.12]}""", """{"v":1,"at":5,"k":"place","n":"Mairie","p":"46.12,-0.42"}""",
            """{"v":1,"at":5,"k":"place","n":"Mairie","p":[46.12,-200]}""", """{"v":1,"at":5,"k":"route","m":"fly",$to}""", """{"v":1,"at":5,"k":"route",$to}""",
            """{"v":1,"at":5,"k":"route","m":"walk"}""", """{"v":1,"at":5,"k":"route","m":"walk","f":{"n":"Gare"},$to}""", """{"v":1,"at":5,"k":"route","m":"walk","f":null,$to}""",
        )) assertNull(bad, Sending.read(bad))
    }

    /** A site that pairs, as web/src/pairing.ts does: one pairing, without its limits. It keeps what it is given and reads none of it. */
    private class Site {
        var phone: JsonObject? = null
        val items = HashMap<String, Pair<Long, Sealed>>()
        val sent = ArrayList<Pair<Long, Sealed>>()
        var n = 0L
        var gone = false
        var down = false
        val asked = ArrayList<String>()

        /** Each kind of request, as it came: its method, its path, the names of what it carried, and whether it said who asks. */
        val kinds = LinkedHashSet<String>()

        fun send(sealed: Sealed) = sent.add(++n to sealed)

        fun put(name: String, sealed: Sealed) {
            items[name] = (items[name]?.first ?: 0L) + 1 to sealed
        }

        private fun names(of: JsonElement?, under: String = ""): List<String> = (of as? JsonObject)?.flatMap { (name, value) -> if (value is JsonObject) names(value, "$under$name.") else listOf(under + name) }.orEmpty()

        fun answer(request: Request): Pair<Int, String> {
            val path = request.url.encodedPath.removePrefix("/api/v1/pairings/")
            asked += "${request.method} $path"
            if (down) return 503 to """{"error":"unavailable"}"""
            val parts = path.split('/')
            val said = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }?.takeIf { it.isNotEmpty() }?.let { Http.JSON.parseToJsonElement(it) }
            kinds += buildJsonObject {
                put("method", request.method)
                put("path", request.url.encodedPath.replace(Regex("/pairings/[A-Za-z0-9_-]{22}"), "/pairings/<id>").replace(Regex("/sent/\\d+$"), "/sent/<n>"))
                put("sends", buildJsonArray { names(said).sorted().forEach { add(JsonPrimitive(it)) } })
                put("as", if (request.header("Authorization") == null) "nobody" else "phone")
            }.toString()
            val missing = 404 to """{"error":"not_found"}"""
            if (gone) return missing
            if (request.method == "POST" && parts.getOrNull(1) == "phone") {
                if (phone != null) return 409 to """{"error":"taken"}"""
                phone = said as JsonObject
                return 201 to "{}"
            }
            // Only the phone that joined is known here.
            if (request.header("Authorization")?.removePrefix("Bearer ")?.let(Sealing::mark) != phone["tokenHash"].str) return missing
            return when {
                request.method == "GET" && parts.size == 1 -> 200 to buildJsonObject {
                    put("phone", buildJsonObject { put("key", phone["key"].str) })
                    put("expiresAt", 0)
                    put("items", buildJsonObject { for ((name, item) in items) put(name, buildJsonObject { put("rev", item.first); put("updatedAt", 0) }) })
                    put("sent", sent.size)
                }.toString()
                request.method == "DELETE" && parts.size == 1 -> (204 to "").also { gone = true }
                request.method == "GET" && parts.getOrNull(1) == "items" -> items[parts[2]]?.let { (rev, s) -> 200 to """{"rev":$rev,"iv":"${s.iv}","ct":"${s.ct}","updatedAt":0}""" } ?: missing
                request.method == "PUT" && parts.getOrNull(1) == "items" -> {
                    val rev = items[parts[2]]?.first ?: 0L
                    if (said["baseRev"].num?.toLong() != rev) 409 to """{"error":"newer","rev":$rev}""" else {
                        items[parts[2]] = rev + 1 to Sealed(said["iv"].str!!, said["ct"].str!!)
                        200 to """{"rev":${rev + 1}}"""
                    }
                }
                request.method == "GET" && parts.getOrNull(1) == "sent" -> 200 to buildJsonObject {
                    put("sent", buildJsonArray { for ((n, s) in sent) add(buildJsonObject { put("n", n); put("iv", s.iv); put("ct", s.ct); put("at", 0) }) })
                }.toString()
                request.method == "DELETE" && parts.getOrNull(1) == "sent" -> (204 to "").also { sent.removeAll { it.first <= parts[2].toLong() } }
                else -> 400 to """{"error":"bad_request"}"""
            }
        }
    }

    /** A phone with its saved places, a site, and the browser whose code is the known one. */
    private inner class Scene(saved: List<SavedPlace> = emptyList()) {
        val site = Site()
        val prefs = Memory()
        val places = MutableStateFlow(saved)
        var clock = 1_766_230_000_000
        val unsent = Unsent(site::answer)
        val pairings = Pairings(Relay(unsent.http()), prefs, places, { places.value = it }, "Pixel de Zoé", CoroutineScope(Dispatchers.Unconfined)) { clock }
        val id = known["id"].str!!

        /** What the browser works out once the phone has joined. */
        fun browser(): Agreed = bytes(site.phone["key"]).let { Pairing.agree(half(known["browser"]["d"]), whole(it), code, it) }

        fun seal(name: String, text: String) = Sealing.seal(browser().key, Pairing.about(id, name), text.encodeToByteArray())
        fun open(name: String, sealed: Sealed) = Sealing.open(browser().key, Pairing.about(id, name), sealed)!!.decodeToString()

        /** The person has typed the digits: the browser says its name. */
        fun confirm(name: String = "Firefox · macOS") = site.put("browser", seal("browser", """{"v":1,"name":"$name"}"""))

        fun join(): Paired = (runBlocking { pairings.join(PairCode.parse(link)!!) } as Joining.Done).with
        fun look() = runBlocking { pairings.look() }
        fun did(what: String) = site.asked.count { it == what }
    }

    /** Yesterday: a place removed long ago is no longer remembered at all. */
    private val lately = System.currentTimeMillis() - 86_400_000

    private fun place(name: String, lat: Double, at: Long) = SavedPlace(id = "id-$name", name = name, position = LatLon(lat, -0.42), created = lately / 1000, updatedAt = lately + at)

    private fun names(written: String) = Http.JSON.parseToJsonElement(written)["places"].list.map { it["name"].str }.toSet()

    private fun written(vararg places: SavedPlace) = buildJsonObject {
        put("v", 1)
        put("places", buildJsonArray { for (p in places) add(Http.JSON.encodeToJsonElement(SavedPlace.serializer(), p)) })
    }.toString()

    @Test
    fun aPhoneThatReadsACodeSharesNothingBeforeTheDigitsAreTyped() {
        val s = Scene(listOf(place("Maison", 46.1, 0)))
        val with = s.join()
        // What went to the site: the phone's half whole, what it will be known by, and a word for the browser alone.
        assertEquals(listOf("POST ${s.id}/phone"), s.site.asked)
        assertEquals(87, s.site.phone["key"].str!!.length)
        assertEquals(Sealing.mark(with.token), s.site.phone["tokenHash"].str)
        assertEquals(43, with.token.length)
        assertEquals("""{"v":1,"name":"Pixel de Zoé"}""", s.open("hello", Sealed(s.site.phone["hello"]["iv"].str!!, s.site.phone["hello"]["ct"].str!!)))
        // The digits on the phone are the ones the browser waits for, and its key is the phone's.
        assertEquals(s.browser().check, with.check)
        assertEquals(4, with.check!!.length)
        assertEquals(Sealing.write(s.browser().key), with.key)
        assertNull(with.browser)
        assertEquals(listOf(with), s.pairings.items.value)

        assertEquals(emptyList<Any>(), s.look())
        assertEquals(listOf("POST ${s.id}/phone", "GET ${s.id}"), s.site.asked)
        assertTrue(s.site.items.isEmpty())

        // Kept from one start of the app to the next.
        assertEquals(listOf(with), Pairings(Relay(s.unsent.http()), s.prefs, s.places, {}, "Pixel de Zoé", CoroutineScope(Dispatchers.Unconfined)).items.value)

        s.confirm()
        assertEquals(emptyList<Any>(), s.look())
        val linked = s.pairings.items.value.single()
        assertEquals("Firefox · macOS", linked.browser)
        assertNull(linked.check)
        val there = Http.JSON.parseToJsonElement(s.open("places", s.site.items["places"]!!.second))
        assertEquals(1.0, there["v"].num)
        assertEquals(listOf("id-Maison" to "Maison"), there["places"].list.map { it["id"].str to it["name"].str })
        assertEquals(LatLon(46.1, -0.42), LatLon.of(there["places"][0]["position"]["lat"].num, there["places"][0]["position"]["lon"].num))
        assertEquals(lately, there["places"][0]["updatedAt"].num?.toLong())
    }

    @Test
    fun thePlacesOfBothComeTogether() {
        val home = place("Maison", 46.1, 0)
        val s = Scene(listOf(home))
        s.join()
        s.confirm()
        s.look()
        assertEquals(1, s.did("PUT ${s.id}/items/places"))
        // Nothing has changed on either side: the site is asked how things are, and no more.
        val before = s.site.asked.size
        s.look()
        assertEquals(listOf("GET ${s.id}"), s.site.asked.drop(before))

        // The browser saves a place, and removes the phone's.
        val cafe = place("Café", 46.2, 1_000)
        s.site.put("places", s.seal("places", written(home.copy(deleted = true, updatedAt = lately + 2_000), cafe)))
        s.look()
        assertEquals(listOf("Café"), s.places.value.filterNot { it.deleted }.map { it.name })
        assertTrue(s.places.value.first { it.name == "Maison" }.deleted)
        // The phone had nothing to add: it writes nothing back.
        assertEquals(1, s.did("PUT ${s.id}/items/places"))

        // The phone saves one.
        val work = place("Travail", 46.3, 3_000)
        s.places.value = s.places.value + work
        s.look()
        assertEquals(2, s.did("PUT ${s.id}/items/places"))
        assertEquals(setOf("Maison", "Café", "Travail"), names(s.open("places", s.site.items["places"]!!.second)))
    }

    @Test
    fun whatTheBrowserSendsIsOpenedOnce() {
        val s = Scene()
        s.join()
        s.confirm()
        val sent = s.seal("sent", """{"v":1,"at":1766230000500,"k":"place","n":"Café des Sélénites","p":[46.11799,-0.42984]}""")
        s.site.send(sent)
        s.site.send(s.seal("sent", """{"v":1,"at":1766230000900,"k":"route","m":"walk","to":{"n":"Gare","p":[46.1212,-0.4257]}}"""))
        // Not a sending, and something sealed for another use: neither is opened, neither stops the rest.
        s.site.send(s.seal("sent", """{"v":1,"at":1766230000950,"k":"shout"}"""))
        s.site.send(s.seal("places", """{"v":1,"at":1766230000960,"k":"place","n":"Ailleurs","p":[1,2]}"""))
        val got = s.look()
        assertEquals(listOf(Sending.Place("Café des Sélénites", LatLon(46.11799, -0.42984)), Sending.Way(TravelMode.Walk, null, Sending.Place("Gare", LatLon(46.1212, -0.4257)))), got.map { it.sending })
        assertEquals(listOf(1L, 2L), got.map { it.n })
        // Until the app says it took them, they wait.
        assertEquals(got, s.look())
        runBlocking { s.pairings.took(got) }
        assertEquals(1, s.did("DELETE ${s.id}/sent/2"))
        assertEquals(listOf(3L, 4L), s.site.sent.map { it.first })
        // What is left has nothing for this phone: it is cleared away.
        assertEquals(emptyList<Any>(), s.look())
        assertTrue(s.site.sent.isEmpty())

        // The site gives the same sealed thing again: it is not opened twice.
        s.site.send(sent)
        assertEquals(emptyList<Any>(), s.look())
        assertTrue(s.site.sent.isEmpty())
        assertEquals(listOf(1766230000500, 1766230000900), s.pairings.items.value.single().taken)
    }

    @Test
    fun aPairingUndoneOrLeftUnfinishedIsForgotten() {
        // Another phone had read the code.
        Scene().let { s ->
            s.site.phone = buildJsonObject { put("key", "x"); put("tokenHash", "y") }
            assertEquals(Joining.Taken, runBlocking { s.pairings.join(PairCode.parse(link)!!) })
            assertTrue(s.pairings.items.value.isEmpty())
        }
        // The code was over.
        Scene().let { s ->
            s.site.gone = true
            assertEquals(Joining.Gone, runBlocking { s.pairings.join(PairCode.parse(link)!!) })
            assertTrue(s.pairings.items.value.isEmpty())
        }
        // The browser gave up after wrong digits: the site knows the pairing no more.
        Scene(listOf(place("Maison", 46.1, 0))).let { s ->
            s.join()
            s.site.gone = true
            s.look()
            assertTrue(s.pairings.items.value.isEmpty())
            assertEquals(1, s.places.value.size)
        }
        // The digits were never typed: after an hour the phone undoes it, at the site too.
        Scene().let { s ->
            s.join()
            s.clock += Pairings.UNSURE_MS - 1
            s.look()
            assertEquals(1, s.pairings.items.value.size)
            s.clock += 2
            s.look()
            assertTrue(s.pairings.items.value.isEmpty())
            assertEquals(1, s.did("DELETE ${s.id}"))
        }
        // A name only the browser could have sealed: one written by someone else leaves the pairing unfinished.
        Scene().let { s ->
            s.join()
            s.site.put("browser", Sealing.seal(ByteArray(32) { 7 }, Pairing.about(s.id, "browser"), """{"v":1,"name":"Intrus"}""".encodeToByteArray()))
            s.look()
            assertNull(s.pairings.items.value.single().browser)
            assertFalse("places" in s.site.items)
        }
        // A site that does not answer changes nothing.
        Scene().let { s ->
            s.join()
            s.confirm()
            s.site.down = true
            assertEquals(emptyList<Any>(), s.look())
            assertEquals(1, s.pairings.items.value.size)
            s.site.down = false
            s.look()
            assertEquals("Firefox · macOS", s.pairings.items.value.single().browser)
        }
        // Undone from the phone: forgotten here at once, and the site is told.
        Scene().let { s ->
            val with = s.join()
            s.confirm()
            s.look()
            runBlocking { s.pairings.unpair(s.pairings.items.value.single()) }
            assertTrue(s.pairings.items.value.isEmpty())
            assertTrue(s.site.gone)
            assertNotNull(with)
        }
    }

    @Test
    fun asksWhatTheSiteTakes() {
        val home = place("Maison", 46.1, 0)
        val s = Scene(listOf(home))
        s.join()
        s.look()
        s.confirm()
        s.look()
        s.site.put("places", s.seal("places", written(home, place("Café", 46.2, 1_000))))
        s.site.send(s.seal("sent", """{"v":1,"at":1766230000500,"k":"place","n":"Café des Sélénites","p":[46.11799,-0.42984]}"""))
        runBlocking { s.pairings.took(s.look()) }
        runBlocking { s.pairings.unpair(s.pairings.items.value.single()) }

        val asked = "[\n" + s.site.kinds.joinToString(",\n") { "  $it" } + "\n]\n"
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }.resolve("testdata/pairing.json")
        if (System.getProperty("pairing.write") == "true") return file.writeText(asked)
        assertEquals("testdata/pairing.json is no longer what the app asks: how to write it again is said above this class", file.readText(), asked)
    }

    @Test
    fun aBrowserThatWroteMeanwhileIsReadAgain() {
        val home = place("Maison", 46.1, 0)
        val s = Scene(listOf(home))
        s.join()
        s.confirm()
        s.look()
        // The browser writes between the phone's reading and its writing: the phone's own writing is refused once.
        val cafe = place("Café", 46.2, 1_000)
        val work = place("Travail", 46.3, 3_000)
        s.places.value = s.places.value + work
        var once = true
        val real = s.site
        val unsent = Unsent { request ->
            if (once && request.method == "PUT" && request.url.encodedPath.endsWith("/items/places")) {
                once = false
                real.put("places", s.seal("places", written(home, cafe)))
            }
            real.answer(request)
        }
        val pairings = Pairings(Relay(unsent.http()), s.prefs, s.places, { s.places.value = it }, "Pixel de Zoé", CoroutineScope(Dispatchers.Unconfined)) { s.clock }
        runBlocking { pairings.look() }
        assertEquals(setOf("Maison", "Café", "Travail"), s.places.value.map { it.name }.toSet())
        assertEquals(setOf("Maison", "Café", "Travail"), names(s.open("places", real.items["places"]!!.second)))
        assertFalse(once)
    }
}
