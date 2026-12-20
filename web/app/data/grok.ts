import { lines, ServiceError } from "./http.ts";
import type { Json } from "./json.ts";

/**
 * Grok, by xAI, through this site's server, which adds the key, chooses the model and keeps nothing at xAI (data/Grok.kt):
 * the assistant's words as they are written, and the tools of the app it asks for.
 */
export type GrokEvent =
	/** A piece of the answer. */
	| { kind: "text"; delta: string }
	/** A tool of the app to use, with its arguments as JSON. */
	| { kind: "call"; callId: string; name: string; arguments: string }
	/** The answer is whole, and what it cost in tokens. */
	| { kind: "done"; input: number; output: number };

const raw = (v: Json): string | null => (typeof v === "string" ? v : null);

/** One line of the stream: a piece of text, a call, the end; null for all the rest. */
export function grokEvent(line: string): GrokEvent | null {
	if (!line.startsWith("data:")) return null;
	const data = line.slice(5).trim();
	if (data === "" || data === "[DONE]") return null;
	let j: Json;
	try {
		j = JSON.parse(data);
	} catch {
		return null;
	}
	switch (raw(j?.type)) {
		case "response.output_text.delta": {
			const delta = raw(j.delta);
			return delta === null ? null : { kind: "text", delta };
		}
		case "response.output_item.done": {
			const item = j.item;
			if (raw(item?.type) !== "function_call") return null;
			const callId = raw(item.call_id);
			const name = raw(item.name);
			return callId && name ? { kind: "call", callId, name, arguments: raw(item.arguments) ?? "{}" } : null;
		}
		case "response.completed":
			return { kind: "done", input: Number(j.response?.usage?.input_tokens ?? 0), output: Number(j.response?.usage?.output_tokens ?? 0) };
		case "response.failed":
		case "response.incomplete":
		case "error":
			throw new ServiceError("ServerError", "Grok", raw(j.response?.error?.message) ?? raw(j.message) ?? raw(j.error?.message) ?? raw(j.type));
		default:
			return null;
	}
}

/** [input]: the conversation so far, in the API's items; [tools]: the functions it may call. */
export async function* respond(input: Json[], tools: Json[], signal?: AbortSignal): AsyncGenerator<GrokEvent> {
	for await (const line of lines("Grok", "grok", "v1/responses", { body: { input, tools, stream: true, store: false, parallel_tool_calls: true }, ...(signal ? { signal } : {}) })) {
		const event = grokEvent(line);
		if (event) yield event;
	}
}
