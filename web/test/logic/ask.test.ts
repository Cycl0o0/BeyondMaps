import { describe, expect, it } from "vite-plus/test";
import { argumentsOf, kept, likeQuestion, moment, prose, referenceOf, SCHEMAS } from "../../app/core/ask.ts";
import { grokEvent } from "../../app/data/grok.ts";
import { ServiceError } from "../../app/data/http.ts";

/** Topo: the places it names, the questions typed in the search, its words, and the stream of Grok (AskTest.kt). */
describe("Topo", () => {
	it("reads places as the assistant names them, in English and in French", () => {
		for (const w of [null, "", "here", "ici", "Ma position", "près de moi", "où je suis"]) expect(referenceOf(w), String(w)).toEqual({ kind: "here" });
		expect(referenceOf("la carte")).toEqual({ kind: "map" });
		expect(referenceOf("Maison")).toEqual({ kind: "home" });
		expect(referenceOf("chez moi")).toEqual({ kind: "home" });
		expect(referenceOf("boulot")).toEqual({ kind: "work" });
		// Only the web version has the phone besides.
		expect(referenceOf("mon téléphone")).toEqual({ kind: "phone" });
		expect(referenceOf("phone")).toEqual({ kind: "phone" });
		expect(referenceOf("46.1185,-0.43")).toEqual({ kind: "at", at: { lat: 46.1185, lon: -0.43 } });
		expect(referenceOf("#2")).toEqual({ kind: "result", index: 2 });
		expect(referenceOf("n°3")).toEqual({ kind: "result", index: 3 });
		expect(referenceOf(" Halle aux Comètes ")).toEqual({ kind: "named", text: "Halle aux Comètes" });
	});

	it("takes a question typed in the search for Topo", () => {
		for (const q of ["un café calme ouvert ?", "Où manger vegan près d'ici", "comment aller à la gare", "how far is the beach", "trouve-moi une pharmacie de garde", "le prochain tram pour rentrer à la maison"]) {
			expect(likeQuestion(q), q).toBe(true);
		}
		for (const q of ["boulangerie", "Halle aux Comètes", "12 rue des Marées", "où"]) expect(likeQuestion(q), q).toBe(false);
	});

	it("reads its words as text", () => {
		const lines = prose("**Café du Quai** est ouvert.\n- à *200 m*\n2. `Vieux-Port`\n## Ensuite");
		expect(lines[0]!.parts).toEqual([
			{ text: "Café du Quai", bold: true },
			{ text: " est ouvert.", bold: false },
		]);
		expect(lines[1]!.mark).toBe("•");
		expect(lines[1]!.parts.map((p) => p.text).join("")).toBe("à 200 m");
		expect(lines[2]!.mark).toBe("2.");
		expect(lines[2]!.parts).toEqual([{ text: "Vieux-Port", bold: false }]);
		expect(lines[3]).toEqual({ parts: [{ text: "Ensuite", bold: true }], mark: null });
	});

	/** Lines as xAI's Responses API streams them, on 18 December 2026: text in pieces, a call whole, then the end. */
	it("reads the stream of Grok", () => {
		const text = [
			"event: response.output_text.delta",
			'data: {"sequence_number": 4, "type": "response.output_text.delta", "content_index": 0, "delta": "Bonjour", "item_id": "msg_1", "output_index": 0, "logprobs": []}',
			'data: {"sequence_number": 5, "type": "response.output_text.delta", "content_index": 0, "delta": " !", "item_id": "msg_1", "output_index": 0, "logprobs": []}',
			'data: {"sequence_number": 6, "type": "response.output_text.done", "content_index": 0, "item_id": "msg_1", "output_index": 0, "text": "Bonjour !"}',
			"",
		].flatMap((line) => grokEvent(line) ?? []);
		expect(text).toEqual([
			{ kind: "text", delta: "Bonjour" },
			{ kind: "text", delta: " !" },
		]);
		const call = grokEvent(
			'data: {"sequence_number": 5, "type": "response.output_item.done", "item": {"arguments": "{\\"query\\":\\"boulangerie\\",\\"near\\":\\"ici\\"}", "call_id": "call-d3c0-0", "name": "search_places", "type": "function_call", "id": "fc_1", "status": "completed"}, "output_index": 0}',
		);
		expect(call).toEqual({ kind: "call", callId: "call-d3c0-0", name: "search_places", arguments: '{"query":"boulangerie","near":"ici"}' });
		// The message item, done, is no call.
		expect(grokEvent('data: {"type": "response.output_item.done", "item": {"type": "message", "content": []}}')).toBeNull();
		expect(grokEvent('data: {"type": "response.completed", "response": {"usage": {"input_tokens": 444, "output_tokens": 20}}}')).toEqual({ kind: "done", input: 444, output: 20 });
		expect(grokEvent("data: [DONE]")).toBeNull();
		expect(grokEvent("data: {not json")).toBeNull();
		expect(() => grokEvent('data: {"type": "response.failed", "response": {"error": {"message": "overloaded"}}}')).toThrow(ServiceError);
		try {
			grokEvent('data: {"type": "error", "message": "bad request"}');
		} catch (e) {
			expect((e as ServiceError).failure).toBe("ServerError");
		}
	});

	/** xAI refuses a tool whose parameters are not an object. */
	it("gives fifteen tools, each well formed", () => {
		expect(SCHEMAS).toHaveLength(15);
		for (const t of SCHEMAS) {
			expect(t.type).toBe("function");
			expect(t.name).toMatch(/^[a-z_]+$/);
			const p = t.parameters as { type: string; properties: Record<string, { enum?: string[] }>; required: string[] };
			expect(p.type).toBe("object");
			for (const r of p.required) expect(Object.keys(p.properties), `${t.name}.${r}`).toContain(r);
			for (const property of Object.values(p.properties)) if (property.enum) expect(property.enum).toEqual(["drive", "transit", "walk", "cycle"]);
		}
		expect(new Set(SCHEMAS.map((t) => t.name)).size).toBe(15);
		// The history stays on the phone.
		expect(SCHEMAS.map((t) => t.name)).not.toContain("history_day");
		expect(SCHEMAS.map((t) => t.name)).toContain("my_phone");
		// The weather is shown, not told: its tool says so to the model that would call it.
		expect(SCHEMAS.find((t) => t.name === "weather")!.description).toContain("You are not told its figures");
	});

	it("sends the last ten questions and what followed them", () => {
		const input = Array.from({ length: 12 }, (_, i) => [{ role: "user", content: `q${i}` }, { role: "assistant", content: `a${i}` }]).flat();
		const sent = kept(input) as { content: string }[];
		expect(sent[0]!.content).toBe("q2");
		expect(sent).toHaveLength(20);
		expect(kept(input.slice(0, 6))).toHaveLength(6);
		// A public site sends less of it along (model/ask.ts): what a visitor may send is held to less.
		const fewer = kept(input, 4) as { content: string }[];
		expect(fewer[0]!.content).toBe("q8");
		expect(fewer).toHaveLength(8);
	});

	it("reads the arguments of a call, whatever comes", () => {
		expect(argumentsOf('{"place":"ici","zoom":15}')).toEqual({ place: "ici", zoom: 15 });
		for (const bad of ["", "[1,2]", "null", "{oops", '"text"']) expect(argumentsOf(bad), bad).toEqual({});
	});

	it("reads a local time", () => {
		const at = new Date(moment("2026-12-18T08:30")!);
		expect([at.getFullYear(), at.getMonth(), at.getDate(), at.getHours(), at.getMinutes()]).toEqual([2026, 11, 18, 8, 30]);
		expect(moment("2026-12-18T08:30:00+01:00")).toBe(at.getTime());
		expect(moment("tomorrow at 8")).toBeNull();
		expect(moment(null)).toBeNull();
	});
});
