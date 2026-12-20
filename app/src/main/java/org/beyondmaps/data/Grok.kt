package org.beyondmaps.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Grok, by xAI, through its Responses API: the assistant's words as they are written, and the tools of the app it asks
 * for. Asked only when the person asks something; nothing is kept on xAI's side (`store: false`).
 */
class Grok(private val http: Http, private val key: String, private val quota: Quota) {
    val available: Boolean get() = key.isNotEmpty()

    /** What comes of a request. */
    sealed interface Event {
        /** A piece of the answer. */
        data class Text(val delta: String) : Event

        /** A tool of the app to use, with its arguments as JSON. */
        data class Call(val callId: String, val name: String, val arguments: String) : Event

        /** The answer is whole, and what it cost in tokens. */
        data class Done(val input: Int, val output: Int) : Event
    }

    /** [input]: the conversation so far, in the API's items; [tools]: the functions it may call. */
    fun respond(input: JsonArray, tools: JsonArray, model: String = MODEL): Flow<Event> {
        if (!available) throw ServiceException(Failure.NoKey, NAME)
        val body = buildJsonObject {
            put("model", model)
            put("input", input)
            put("tools", tools)
            put("store", false)
            put("stream", true)
            put("parallel_tool_calls", true)
        }
        val request = Request.Builder().url(URL).header("Authorization", "Bearer $key").header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(JSON_TYPE)).build()
        return http.lines(NAME, request, key).onStart { quota.spend(Product.Grok) }.mapNotNull { event(it) }
    }

    companion object {
        const val NAME = "Grok"
        private const val URL = "https://api.x.ai/v1/responses"

        /** The fastest of xAI's models at choosing tools: about a second to the first call. */
        const val MODEL = "grok-4.20-0309-non-reasoning"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        /** Text as it is, spaces included: the pieces of an answer are glued back together. */
        private val JsonElement?.raw: String? get() = (this as? JsonPrimitive)?.contentOrNull

        /** One line of the stream: a piece of text, a call, the end; null for all the rest. */
        internal fun event(line: String): Event? {
            if (!line.startsWith("data:")) return null
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") return null
            val j = runCatching { Http.JSON.parseToJsonElement(data) }.getOrNull() ?: return null
            return when (j["type"].raw) {
                "response.output_text.delta" -> j["delta"].raw?.let { Event.Text(it) }
                "response.output_item.done" -> j["item"].takeIf { it["type"].raw == "function_call" }?.let { item ->
                    Event.Call(item["call_id"].raw ?: return null, item["name"].raw ?: return null, item["arguments"].raw ?: "{}")
                }
                "response.completed" -> j["response"]["usage"].let { u -> Event.Done(u["input_tokens"].int ?: 0, u["output_tokens"].int ?: 0) }
                "response.failed", "response.incomplete", "error" -> throw ServiceException(
                    Failure.ServerError, NAME, (j["response"]["error"]["message"] ?: j["message"] ?: j["error"]["message"]).raw ?: j["type"].raw,
                )
                else -> null
            }
        }
    }
}
