// What the page of a live position says, and when: its words, its figures, its states, its map.
import { validateStyleMin } from "@maplibre/maplibre-gl-style-spec";
import { describe, expect, it } from "vite-plus/test";
import { phoneName } from "../../app/core/text.ts";
import { ageOf, type Facts, isArrival, isOver, LIVE_MS, phaseOf, phoneTime, whoOf } from "../../open/phase.ts";
import { lookOf, mapStyle, placeMark } from "../../open/style.ts";
import { palettes } from "../../shared/generated/palettes.ts";
import { decimal, Figures, imperialIn, languageOf, placeOf, together, wordsIn } from "../../open/words.ts";
import { readPayload, type SharePayload, type ShareUpdate } from "../../shared/protocol.ts";

const MIN = 60_000;
const NOW = Date.parse("2026-12-17T14:00:00+01:00");
const update = (more: Partial<SharePayload> = {}, receivedAt = NOW): ShareUpdate => ({ payload: { v: 1, seq: 1, t: NOW, sent: NOW, lat: 46.1178, lon: -0.4292, ...more }, receivedAt, viewers: null });
const plain = (text: string) => text.replaceAll("\u00A0", " ");

describe("the language of the page", () => {
	it("is the first the browser knows of the two", () => {
		expect(languageOf(["fr-FR", "en"])).toBe("fr");
		expect(languageOf(["de", "fr-CH", "en"])).toBe("fr");
		expect(languageOf(["en-US", "fr"])).toBe("en");
		expect(languageOf(["es"])).toBe("en");
		expect(languageOf([])).toBe("en");
		// Friulian is not French.
		expect(languageOf(["fur", "en"])).toBe("en");
	});

	it("says the same things in both", () => {
		const shape = (value: unknown): unknown => (typeof value === "object" && value !== null ? Object.fromEntries(Object.entries(value).map(([k, v]) => [k, shape(v)])) : typeof value);
		expect(shape(wordsIn("en"))).toEqual(shape(wordsIn("fr")));
	});
});

describe("figures", () => {
	const fr = new Figures("fr", false);
	const en = new Figures("en", false);
	const us = new Figures("en", true);

	it("are written as the app writes them (core/Format.kt)", () => {
		expect([0.4, 12, 63, 187, 430, 994, 1_234, 9_949, 12_600].map((m) => plain(together(fr.distance(m))))).toEqual(["0 m", "12 m", "65 m", "185 m", "430 m", "990 m", "1,2 km", "9,9 km", "13 km"]);
		expect(plain(together(en.distance(1_234)))).toBe("1.2 km");
		expect([30, 100, 1_000, 30_000].map((m) => plain(together(us.distance(m))))).toEqual(["100 ft", "350 ft", "0.6 mi", "19 mi"]);
		expect([plain(fr.accuracy(0.2)), plain(fr.accuracy(5)), plain(us.accuracy(5))]).toEqual(["± 1 m", "± 5 m", "± 16 ft"]);
		expect([together(fr.speed(1.4)), together(us.speed(13.4))].map(plain)).toEqual(["5 km/h", "30 mph"]);
		expect([315, 0, 359.7, 337.5, 270].map((d) => fr.heading(d))).toEqual(["315° NO", "0° N", "0° N", "338° N", "270° O"]);
		expect(en.heading(225)).toBe("225° SW");
		expect([plain(fr.percent(78.4)), en.percent(100)]).toEqual(["78 %", "100%"]);
	});

	it("tell time left and age in words", () => {
		expect([1, 29_000, 12 * MIN, 59.6 * MIN, 95 * MIN, 27 * 60 * MIN].map((ms) => plain(fr.duration(ms)))).toEqual(["1 min", "1 min", "12 min", "1 h 00", "1 h 35", "1 j 3 h"]);
		expect(plain(en.duration(27 * 60 * MIN))).toBe("1 d 3 h");
		expect([fr.timeLeft(12 * MIN), fr.timeLeft(65 * MIN)]).toEqual([["12", "min"], ["1:05", "h"]]);
		expect([-5, 0, 24_900, 25_000, 40_500, 59_999, 60_000, 4 * MIN].map((ms) => plain(fr.age(ms)))).toEqual(["à l’instant", "à l’instant", "à l’instant", "il y a 25 s", "il y a 40 s", "il y a 59 s", "il y a 1 min", "il y a 4 min"]);
		expect(plain(en.age(40_000))).toBe("40 s ago");
	});

	it("name the day when it is another", () => {
		const at = (hours: number) => fr.moment(NOW + hours * 60 * MIN, NOW);
		expect(at(1)).toMatch(/^\d\d:\d\d$/);
		expect(at(24)).toMatch(/^demain \d\d:\d\d$/);
		expect(at(-24)).toMatch(/^hier \d\d:\d\d$/);
		expect(at(72)).toMatch(/^dim\. \d\d:\d\d$/);
		expect(at(24 * 20)).toMatch(/^6 janv\. \d\d:\d\d$/);
	});

	it("are miles where miles are used", () => {
		expect([["en-US"], ["en-GB"], ["fr-FR"], ["fr-US", "en"], []].map(imperialIn)).toEqual([true, false, false, true, false]);
	});
});

describe("where they are", () => {
	it("is the street, then the town", () => {
		expect(placeOf("3 Place des Éclipses, 96100 Sainte-Lune, France", "France", "FR", "fr")).toEqual({ street: "3 Place des Éclipses", town: "96100 Sainte-Lune" });
		// The country is worth saying to who is elsewhere, in whatever language the phone wrote it.
		expect(placeOf("3 Place des Éclipses, 96100 Sainte-Lune, France", "France", "GB", "en")).toEqual({ street: "3 Place des Éclipses", town: "96100 Sainte-Lune, France" });
		expect(placeOf("Marienplatz 1, 80331 München, Germany", "Germany", "DE", "fr")).toEqual({ street: "Marienplatz 1", town: "80331 München" });
		expect(placeOf("France", "France", "FR", "fr")).toEqual({ street: "France", town: "" });
		expect(placeOf(undefined, undefined, "FR", "fr")).toBeNull();
		expect(placeOf(" , ", undefined, undefined, "fr")).toBeNull();
		expect(decimal(46.118, -0.4298)).toBe("46.118000, -0.429800");
	});
});

describe("the state of the page", () => {
	const facts = (more: Partial<Facts>): Facts => ({ state: "live", endReason: null, expiresAt: NOW + 60 * MIN, endedAt: null, last: update(), age: 0, ...more });

	it("follows the connection, the age of the position and the end of the share", () => {
		expect(phaseOf(facts({ state: "connecting", last: null }))).toBe("connecting");
		expect(phaseOf(facts({ last: null }))).toBe("waiting");
		expect(phaseOf(facts({ state: "reconnecting", last: null }))).toBe("offline");
		expect(phaseOf(facts({ state: "not_found", last: null }))).toBe("gone");
		expect(phaseOf(facts({ state: "bad_key", last: null }))).toBe("sealed");
		expect(phaseOf(facts({}))).toBe("live");
		expect(phaseOf(facts({ age: LIVE_MS }))).toBe("live");
		expect(phaseOf(facts({ age: LIVE_MS + 1 }))).toBe("quiet");
		// Whose silence it is matters first.
		expect(phaseOf(facts({ state: "reconnecting", age: LIVE_MS + 1 }))).toBe("lost");
		// One that does not open after one that did: the last good one stays.
		expect(phaseOf(facts({ state: "bad_key" }))).toBe("live");
	});

	it("tells the ways a share can end", () => {
		const ended = (more: Partial<Facts>) => phaseOf(facts({ state: "ended", endedAt: NOW, ...more }));
		expect(ended({ endReason: "stopped" })).toBe("stopped");
		expect(ended({ endReason: "expired" })).toBe("expired");
		// Nobody said why: it was its time, or it was not.
		expect(ended({ expiresAt: NOW + 2_000 })).toBe("expired");
		expect(ended({ expiresAt: NOW + 20 * MIN })).toBe("stopped");
		expect(ended({ expiresAt: null })).toBe("stopped");
		const there = update({ dest: "Maison", eta: NOW + 40_000 });
		expect(ended({ endReason: "stopped", last: there })).toBe("arrived");
		expect(isArrival(there)).toBe(true);
		expect(ended({ endReason: "stopped", last: update({ dest: "Maison", eta: NOW + 12 * MIN }) })).toBe("stopped");
		// Without a time of arrival it is not known, and not said.
		expect(ended({ endReason: "stopped", last: update({ dest: "Maison" }) })).toBe("stopped");
		expect(["stopped", "expired", "arrived", "gone"].every((p) => isOver(p as "stopped"))).toBe(true);
		expect(["live", "quiet", "lost"].some((p) => isOver(p as "live"))).toBe(false);
	});

	it("measures ages on one clock at a time", () => {
		// Two minutes old when it was sent, received ten seconds ago; the phone's clock is an hour ahead.
		const late = update({ t: NOW + 58 * MIN, sent: NOW + 60 * MIN }, NOW - 10_000);
		expect(ageOf(late, NOW)).toBe(2 * MIN + 10_000);
		expect(phoneTime(NOW + 70 * MIN, late)).toBe(NOW + 10 * MIN - 10_000);
		// A second on the way is not a clock that is wrong.
		expect(phoneTime(NOW, update({}, NOW + 1_200))).toBe(NOW);
	});
});

describe("a position", () => {
	it("may say where they go, when they arrive, how, and since when they rest", () => {
		const said = { v: 1, seq: 1, t: 1, lat: 0, lon: 0, dest: "Maison", eta: 2, mode: "cycle", still: 0 };
		expect(readPayload(said)).toEqual(said);
		expect(readPayload({ ...said, dest: "", eta: "2", mode: "teleport", still: null })).toEqual({ v: 1, seq: 1, t: 1, lat: 0, lon: 0 });
		expect(readPayload({ ...said, dest: "x".repeat(500) }).dest!.length).toBe(120);
		expect(readPayload({ ...said, mode: ["walk"] }).mode).toBeUndefined();
	});
});

describe("a position without a name", () => {
	// The phone sends a name only when the person typed one: the field is then missing, or null in what it keeps for the site.
	const bare = { v: 1, seq: 3, t: NOW, lat: 52.5219, lon: 13.4132 };

	it("is read as one that has none", () => {
		expect(readPayload(bare).name).toBeUndefined();
		for (const name of [null, "", 5]) expect("name" in readPayload({ ...bare, name })).toBe(false);
		expect(readPayload({ ...bare, name: "Sam" }).name).toBe("Sam");
	});

	it("takes the name of the owner's own page, and none on the page of anyone's share", () => {
		expect(whoOf(readPayload({ ...bare, name: null }), "Robin")).toBe("Robin");
		expect(whoOf(readPayload(bare), "Robin")).toBe("Robin");
		expect(whoOf(readPayload({ ...bare, name: "Sam" }), "Robin")).toBe("Sam");
		expect(whoOf(readPayload(bare), undefined)).toBeUndefined();
		expect(whoOf(readPayload(bare), "")).toBeUndefined();
	});

	it("is the owner's phone in the app", () => {
		expect(phoneName("Robin", null, undefined)).toBe("Robin");
		expect(phoneName("Robin", "", "  ")).toBe("Robin");
		expect(phoneName("Robin", null, "Sam")).toBe("Sam");
		expect(phoneName("Robin", "Alex", "Sam")).toBe("Alex");
	});
});

describe("the map", () => {
	it("takes the colors of the theme it is given, and none of another", () => {
		const all = (look: object) => JSON.stringify(look);
		for (const mode of ["light", "dark"] as const) {
			const [plum, teal] = [lookOf(palettes.plum[mode]), lookOf(palettes.teal[mode])];
			expect(plum.land).toBe(palettes.plum[mode].ground);
			expect(plum.land).not.toBe(teal.land);
			for (const color of all(plum).match(/"#[^"]*"/g) ?? []) expect(color).toMatch(/^"#[0-9a-f]{6}"$/);
		}
		// By day the roads and the water are those Mapbox Standard is given.
		expect(lookOf(palettes.plum.light).water[0]).toBe(palettes.plum.light.map.water);
		expect(lookOf(palettes.plum.light).motorway).toBe(palettes.plum.light.map.motorways);
	});

	it("is a style MapLibre takes, by night and by day", () => {
		for (const night of [true, false]) for (const language of ["fr", "en"]) expect(validateStyleMin(mapStyle(night, language) as never).map((e) => e.message)).toEqual([]);
	});

	it("asks nothing but tiles of anyone else", () => {
		const text = JSON.stringify(mapStyle(true, "fr"));
		expect([...text.matchAll(/https?:\/\/[^"]+/g)].map((m) => m[0])).toEqual(["https://tiles.openfreemap.org/planet"]);
		expect(text).not.toMatch(/"glyphs"|"sprite"/);
	});

	it("has a mark for every place it names", () => {
		const layer = mapStyle(false, "fr").layers.find((l) => l.id === "place-name") as { layout: { "icon-image": unknown[] } };
		const marks = layer.layout["icon-image"].filter((x): x is string => typeof x === "string" && x.startsWith("place-"));
		expect(marks.length).toBeGreaterThan(15);
		for (const mark of marks) expect(placeMark(mark, true)?.icon, mark).toMatch(/^M/);
		expect(placeMark("room", true)).toBeNull();
		expect(placeMark("place-999", true)).toBeNull();
	});
});
