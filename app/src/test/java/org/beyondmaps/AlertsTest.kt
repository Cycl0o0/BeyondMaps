package org.beyondmaps

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.beyondmaps.core.Alert
import org.beyondmaps.core.Alerts
import org.beyondmaps.core.Concern
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class AlertsTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val all = Json.parseToJsonElement(java.io.File("../testdata/answers/alerts.json").readText()).jsonArray.map { it.jsonObject }.map { o ->
        fun s(k: String) = o[k]?.jsonPrimitive?.content
        Triple(s("town")!!, o["lines"]!!.jsonArray.map { it.jsonPrimitive.content }, Alert(
            Alerts.title(s("headerText")!!), Alerts.plain(s("descriptionText")!!), s("effect"), s("cause"),
            o["impactPeriod"]!!.jsonArray.map { p -> p.jsonObject.let { Alert.Period(it["start"]?.jsonPrimitive?.content?.let(Instant::parse), it["end"]?.jsonPrimitive?.content?.let(Instant::parse)) } },
        ))
    }

    private val evening = Instant.parse("2026-12-17T21:00:00Z")

    private fun concern(title: String, stops: List<String>, headsign: String? = null, from: Instant = evening) =
        Alerts.concern(all.first { title in it.third.title }.third, Alerts.Ride(stops, headsign, from, from.plusSeconds(1200)), paris)

    /** Some thirty messages of three made-up networks, on one evening (testdata/README.md): only what is about the whole line, and now, is for anyone. */
    @Test
    fun mostMessagesAreForOthers() {
        val here = all.filter { Alerts.concern(it.third, Alerts.Ride(listOf("Nulle Part Ici"), null, evening, evening.plusSeconds(1200)), paris) == Concern.Here }
        assertEquals(listOf("Courses non assurées", "Grève du 17/12"), here.map { it.third.title })
    }

    @Test
    fun aStopOfTheRideBringsItsMessage() {
        assertEquals(Concern.Here, concern("Report de l'arrêt Lavoir", listOf("Nadir", "Lavoir")))
        assertEquals(Concern.Here, concern("itinéraire scindé", listOf("Zénith", "Aurore")))
        assertEquals(Concern.Here, concern("Tram T1 : perturbations", listOf("Perséides", "Voie Lactée")))
        assertEquals(Concern.Aside, concern("Tram T1 : perturbations", listOf("Port des Syzygies", "Éclipses")))
        // A strike at one end of the line: the rest of it runs as usual, the message says so.
        assertEquals(Concern.Aside, concern("Ligne R2 : grève locale", listOf("Gare de Sainte-Lune", "Les Quatre-Vents")))
        assertEquals(Concern.Here, concern("Ligne R2 : grève locale", listOf("Les Quatre-Vents", "Val-d'Aurore", "Clair-de-Terre")))
        // Lifts out of order change nothing to when one arrives.
        assertEquals(Concern.Aside, concern("ASCENSEURS", listOf("Éclipses", "Marées")))
    }

    @Test
    fun theOtherWayIsNotOurs() {
        val moved = "Arrêt Éclipses déplacé"
        assertEquals(Concern.Here, concern(moved, listOf("Marées", "Éclipses"), "Observatoire"))
        assertEquals(Concern.Aside, concern(moved, listOf("Éclipses", "Marées"), "Port des Syzygies"))
        assertEquals(Concern.Here, concern("Bus 12", listOf("Zénith", "Apogée"), "Gare de Sainte-Lune"))
        assertEquals(Concern.Aside, concern("Bus 12", listOf("Apogée", "Zénith"), "Capitainerie"))
        // To the terminus is only how the way is called: it says nothing of that stop.
        assertEquals(Concern.Aside, concern("Bus 12", listOf("Capitainerie", "Gare de Sainte-Lune"), "Gare de Sainte-Lune"))
    }

    @Test
    fun eachAtItsTime() {
        assertEquals(Concern.Later, concern("Grève du 19/12", listOf("Grand Quai")))
        assertEquals(Concern.Later, concern("Manifestations 19/12", listOf("Sémaphore")))
        assertEquals(Concern.Later, concern("Vacances 2026", listOf("Gare de Sainte-Lune")))
        // The last trains of the week: before half past eleven they run, after it they do not.
        val works = "R2 : Sainte-Lune ↔ Clair-de-Terre 07/12-01/01"
        assertEquals(Concern.Later, concern(works, listOf("Gare de Sainte-Lune", "Clair-de-Terre")))
        assertEquals(Concern.Here, concern(works, listOf("Gare de Sainte-Lune", "Clair-de-Terre"), from = Instant.parse("2026-12-17T22:40:00Z")))
        // Over.
        assertEquals(null, concern("Grève du 17/12", listOf("Grand Quai"), from = Instant.parse("2026-12-18T08:00:00Z")))
        // On Saturdays, and the 17th is a Thursday.
        assertEquals(Concern.Aside, concern("Marché des Marées", listOf("Marées")))
    }

    @Test
    fun oneMessageOnceAndOursFirst() {
        // The ten messages of one tram line of Port-Solstice.
        val line = all.filter { "B" in it.second && it.first == "Port-Solstice" }.map { it.third }
        assertEquals(10, line.size)
        val told = Alerts.sort(line + line, Alerts.Ride(listOf("Grand Quai", "Sémaphore"), null, evening, evening.plusSeconds(600)), paris)
        assertEquals(line.size, told.size)
        assertEquals("Grève du 17/12", told.first().alert.title)
        assertEquals(listOf(Concern.Here) + List(line.size - 1) { Concern.Later }, told.map { it.concern })
    }

    @Test
    fun webPagesAreReadAsText() {
        assertEquals("Ligne R2 - l’offre\nPrévoir 3 trains sur 4", Alerts.plain("<p>Ligne R2 - l&#8217;offre<br><br>Pr&#233;voir&nbsp;3 trains sur 4</p>"))
        assertEquals("• Ligne A\n• Ligne B", Alerts.plain("<ul><li>Ligne A</li><li>Ligne&#32;B</li></ul>"))
        assertEquals("Sainte-Lune ↔ Clair-de-Terre & Port-Solstice", Alerts.plain("Sainte-Lune <-> Clair-de-Terre &amp; Port-Solstice"))
        assertEquals("Manifestations 19/12 : perturbations", Alerts.title("🟠 Manifestations 19/12 : perturbations ⚠️"))
        assertEquals("&inconnu;", Alerts.plain("&inconnu;"))
    }
}
