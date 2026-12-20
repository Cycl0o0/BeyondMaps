package org.beyondmaps

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Prose
import org.beyondmaps.core.Questions
import org.beyondmaps.core.Reference
import org.beyondmaps.data.Failure
import org.beyondmaps.data.Grok
import org.beyondmaps.data.ServiceException
import org.beyondmaps.ui.SCHEMAS
import org.beyondmaps.ui.skyShown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Topo: the places it names, the questions typed in the search, its words, and the stream of Grok. */
class AskTest {
    /** Grok writes "ici" for "here" as often as not. */
    @Test
    fun placesAsTheAssistantNamesThem() {
        for (w in listOf(null, "", "here", "ici", "Ma position", "près de moi", "où je suis")) assertEquals(w, Reference.Here, Reference.of(w))
        assertEquals(Reference.Shown, Reference.of("la carte"))
        assertEquals(Reference.Home, Reference.of("Maison"))
        assertEquals(Reference.Home, Reference.of("chez moi"))
        assertEquals(Reference.Work, Reference.of("boulot"))
        assertEquals(Reference.At(LatLon(46.1185, -0.43)), Reference.of("46.1185,-0.43"))
        assertEquals(Reference.Result(2), Reference.of("#2"))
        assertEquals(Reference.Result(3), Reference.of("n°3"))
        assertEquals(Reference.Named("Halle aux Comètes"), Reference.of(" Halle aux Comètes "))
    }

    @Test
    fun aQuestionGoesToTopo() {
        for (q in listOf("un café calme ouvert ?", "Où manger vegan près d'ici", "comment aller à la gare", "how far is the beach", "trouve-moi une pharmacie de garde", "le prochain tram pour rentrer à la maison"))
            assertTrue(q, Questions.like(q))
        for (q in listOf("boulangerie", "Halle aux Comètes", "12 rue des Marées", "où")) assertFalse(q, Questions.like(q))
    }

    @Test
    fun itsWordsReadAsText() {
        val lines = Prose.read("**Café du Quai** est ouvert.\n- à *200 m*\n2. `Vieux-Port`\n## Ensuite")
        assertEquals(listOf(Prose.Part("Café du Quai", true), Prose.Part(" est ouvert.", false)), lines[0].parts)
        assertEquals("•", lines[1].mark)
        assertEquals("à 200 m", lines[1].parts.joinToString("") { it.text })
        assertEquals("2.", lines[2].mark)
        assertEquals("Vieux-Port", lines[2].parts.single().text)
        assertEquals(listOf(Prose.Part("Ensuite", true)), lines[3].parts)
        assertNull(lines[3].mark)
    }

    /** Lines as xAI's Responses API streams them, on 18 December 2026: text in pieces, a call whole, then the end. */
    @Test
    fun theStreamOfGrok() {
        val text = listOf(
            "event: response.output_text.delta",
            """data: {"sequence_number": 4, "type": "response.output_text.delta", "content_index": 0, "delta": "Bonjour", "item_id": "msg_1", "output_index": 0, "logprobs": []}""",
            """data: {"sequence_number": 5, "type": "response.output_text.delta", "content_index": 0, "delta": " !", "item_id": "msg_1", "output_index": 0, "logprobs": []}""",
            """data: {"sequence_number": 6, "type": "response.output_text.done", "content_index": 0, "item_id": "msg_1", "output_index": 0, "text": "Bonjour !"}""",
            "",
        ).mapNotNull { Grok.event(it) }
        assertEquals(listOf(Grok.Event.Text("Bonjour"), Grok.Event.Text(" !")), text)
        val call = Grok.event("""data: {"sequence_number": 5, "type": "response.output_item.done", "item": {"arguments": "{\"query\":\"boulangerie\",\"near\":\"ici\"}", "call_id": "call-d3c0-0", "name": "search_places", "type": "function_call", "id": "fc_1", "status": "completed"}, "output_index": 0}""")
        assertEquals(Grok.Event.Call("call-d3c0-0", "search_places", """{"query":"boulangerie","near":"ici"}"""), call)
        // The message item, done, is no call.
        assertNull(Grok.event("""data: {"type": "response.output_item.done", "item": {"type": "message", "content": []}}"""))
        assertEquals(Grok.Event.Done(444, 20), Grok.event("""data: {"type": "response.completed", "response": {"usage": {"input_tokens": 444, "output_tokens": 20}}}"""))
        try {
            Grok.event("""data: {"type": "response.failed", "response": {"error": {"message": "overloaded"}}}""")
            fail()
        } catch (e: ServiceException) {
            assertEquals(Failure.ServerError, e.failure)
        }
    }

    /** xAI refuses a tool whose parameters are not an object. */
    @Test
    fun everyToolIsWellFormed() {
        assertEquals(16, SCHEMAS.size)
        for (t in SCHEMAS) {
            val o = t.jsonObject
            assertEquals("function", o["type"]!!.jsonPrimitive.content)
            assertTrue(o["name"]!!.jsonPrimitive.content.matches(Regex("[a-z_]+")))
            val p = o["parameters"] as JsonObject
            assertEquals("object", p["type"]!!.jsonPrimitive.content)
            val properties = p["properties"]!!.jsonObject.keys
            for (r in p["required"]!!.jsonArray) assertTrue((r as JsonPrimitive).content in properties)
        }
        assertEquals(16, SCHEMAS.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet().size)
    }

    /** AccuWeather's terms keep its data from AI models: the assistant learns that the weather is shown, and nothing of it. */
    @Test
    fun theWeatherIsShownNotTold() {
        val told = skyShown("Sainte-Lune").jsonObject
        assertEquals(setOf("shown", "place", "note"), told.keys)
        assertEquals("Sainte-Lune", told["place"]!!.jsonPrimitive.content)
        // Not a figure in it, whatever the weather was.
        assertFalse(told.toString().any { it.isDigit() })
        assertEquals("the point asked for", skyShown(null).jsonObject["place"]!!.jsonPrimitive.content)
        val tool = SCHEMAS.first { it.jsonObject["name"]!!.jsonPrimitive.content == "weather" }.jsonObject
        assertTrue("not told its figures" in tool["description"]!!.jsonPrimitive.content)
    }
}
