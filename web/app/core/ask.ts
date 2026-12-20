import type { LatLon } from "./latlon.ts";
import { folded } from "./text.ts";

/** How a place is named in what the assistant asks of the app, before it is found (core/Ask.kt). */
export type Reference =
	/** Where the person is. */
	| { kind: "here" }
	/** What the map shows. */
	| { kind: "map" }
	| { kind: "home" }
	| { kind: "work" }
	/** Where the person's phone is, as it shows itself to this site: only the web version has one besides. */
	| { kind: "phone" }
	| { kind: "at"; at: LatLon }
	/** The [index]th place of the last search, from 1. */
	| { kind: "result"; index: number }
	| { kind: "named"; text: string };

const HERE = new Set(["here", "ici", "me", "moi", "my position", "ma position", "current position", "position actuelle", "my location", "current location", "where i am", "ou je suis", "near me", "pres de moi", "autour de moi"]);
const MAP = new Set(["map", "carte", "the map", "la carte", "on the map", "sur la carte", "shown", "what the map shows"]);
const HOME = new Set(["home", "maison", "chez moi", "my home", "ma maison", "domicile", "at home", "a la maison"]);
const WORK = new Set(["work", "travail", "boulot", "bureau", "office", "my work", "mon travail", "mon boulot", "au travail", "au boulot"]);
const PHONE = new Set(["phone", "my phone", "the phone", "telephone", "mon telephone", "le telephone", "portable", "mon portable"]);

/** `44.84, -0.57`. */
function coordinates(text: string): LatLon | null {
	const m = /^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,; ]\s*(-?\d{1,3}(?:\.\d+)?)\s*$/.exec(text);
	if (!m) return null;
	const lat = Number(m[1]);
	const lon = Number(m[2]);
	return Math.abs(lat) <= 90 && Math.abs(lon) <= 180 ? { lat, lon } : null;
}

/** The words for each, in English and French, as the assistant writes them: it translates "here" as often as not. */
export function referenceOf(text: string | null | undefined): Reference {
	const t = (text ?? "").trim();
	if (t === "") return { kind: "here" };
	const f = folded(t);
	if (HERE.has(f)) return { kind: "here" };
	if (MAP.has(f)) return { kind: "map" };
	if (HOME.has(f)) return { kind: "home" };
	if (WORK.has(f)) return { kind: "work" };
	if (PHONE.has(f)) return { kind: "phone" };
	const at = coordinates(t);
	if (at) return { kind: "at", at };
	const n = /^(?:#|n°|no\.?|result|résultat|resultat|lieu|place)\s*(\d{1,2})$/i.exec(t);
	if (n) return { kind: "result", index: Number(n[1]) };
	return { kind: "named", text: t };
}

const START = new Set([
	"comment", "ou", "quel", "quelle", "quels", "quelles", "quand", "combien", "pourquoi", "est", "trouve", "trouvemoi", "montre", "montremoi", "emmene", "je", "j", "dis", "raconte",
	"how", "where", "what", "which", "when", "why", "is", "are", "can", "could", "find", "show", "take", "should", "tell",
]);

/** What is typed in the search reads as a question for the assistant rather than as a name. */
export function likeQuestion(text: string): boolean {
	const t = text.trim();
	if (t.endsWith("?")) return true;
	const words = folded(t).split(" ").filter((w) => w !== "");
	return words.length >= 5 || (words.length >= 2 && START.has(words[0]!));
}

export interface Part {
	text: string;
	bold: boolean;
}

/** A line, with its list mark: `•`, `2.`, or none. A heading is a line in bold. */
export interface Line {
	parts: Part[];
	mark: string | null;
}

const plain = (s: string) => s.replaceAll("`", "").replace(/(?<![\w*])[*_]([^*_\n]+)[*_](?![\w*])/g, "$1");
const parts = (s: string): Part[] => s.split("**").flatMap((piece, i) => (plain(piece) === "" ? [] : [{ text: plain(piece), bold: i % 2 === 1 }]));

/** What the assistant writes, read as text with a little markdown: bold, lists and headings; the rest stays as it is. */
export function prose(text: string): Line[] {
	return text
		.trim()
		.split("\n")
		.map((raw) => {
			const bullet = /^\s*[-*•]\s+(.*)$/.exec(raw);
			const number = /^\s*(\d{1,2})[.)]\s+(.*)$/.exec(raw);
			const heading = /^\s*#{1,6}\s+(.*)$/.exec(raw);
			if (bullet) return { parts: parts(bullet[1]!), mark: "•" };
			if (number) return { parts: parts(number[2]!), mark: `${number[1]}.` };
			if (heading) return { parts: [{ text: plain(heading[1]!), bold: true }], mark: null };
			return { parts: parts(raw), mark: null };
		});
}

// ----- what the assistant may ask the app (ui/AskModel.kt) -----

type Schema = Record<string, unknown>;
const asText = (description: string, values?: string[]): Schema => (values ? { type: "string", description, enum: values } : { type: "string", description });
const asInteger = (description: string): Schema => ({ type: "integer", description });
const asBoolean = (description: string): Schema => ({ type: "boolean", description });
const schema = (properties: Record<string, Schema> = {}, required: string[] = []): Schema => ({ type: "object", properties, required });

const PLACE =
	'A place: "here" (where the person is), "map" (the middle of what the map shows), "phone" (where their phone is), "home", "work", the name of a saved place, a name or an address, "lat,lon", or "#n" for the n-th place of the last search.';
const WAYS = ["drive", "transit", "walk", "cycle"];

export const TOOLS: { name: string; description: string; parameters: Schema }[] = [
	{ name: "map_context", description: 'What the person is looking at: the middle and scale of the map, its view and provider, and the place, route, stop or vehicle open in the app. Call it when they say "this", "here on the map", "ce lieu", "cet itinéraire". It gives coordinates, not what is there: for that, call what_is_here or address with "map".', parameters: schema() },
	{ name: "where_am_i", description: "Where the person is, as this browser measures it: position, accuracy, speed, heading, altitude, and the address as each map service (HERE, TomTom, Mapbox, Esri) gives it. When the browser does not know, my_phone may.", parameters: schema() },
	{ name: "my_phone", description: "Where the person's phone is, as it shows itself live to this site: position, how long ago, battery, where it is going and when it arrives, and the address as each map service gives it.", parameters: schema() },
	{ name: "address", description: "The address of a point as each map service (HERE, TomTom, Mapbox, Esri) gives it, and whether they agree.", parameters: schema({ place: asText(PLACE) }, ["place"]) },
	{
		name: "what_is_here",
		description: "What is at and around a point in the map data of Mapbox, HERE, TomTom and Esri: points of interest, roads, buildings, water, nature, with distances; the elevation by each service; coordinates in DMS, UTM, Lambert-93 and Plus Code; sunrise and sunset.",
		parameters: schema({ place: asText(PLACE) }, ["place"]),
	},
	{
		name: "search_places",
		description: "Search places (businesses, landmarks, addresses) in HERE, TomTom, Mapbox and Esri at once. Results are shown on the map and as rows; later tools can name them #1, #2…",
		parameters: schema({ query: asText("What to look for: a name, a kind of place or an address."), near: asText(`${PLACE} Default: here, or the map.`), open_now: asBoolean("Only places open now.") }, ["query"]),
	},
	{ name: "place_details", description: "Everything the services know of one place: address, opening hours and whether it is open, phone, website, rating, price, and which services know it.", parameters: schema({ place: asText(PLACE) }, ["place"]) },
	{
		name: "directions",
		description: "Routes between two places from every service (Mapbox, HERE, TomTom, Esri, Valhalla; Transitous and HERE by public transport), the same way once with the time each service gives it: by car with traffic and tolls; by public transport with lines, departures, delays and disruptions; on foot; by bike. Each with duration, distance, arrival and CO2e (ADEME). Shown on the map.",
		parameters: schema(
			{
				to: asText(PLACE),
				from: asText(`${PLACE} Default: here.`),
				mode: asText("How to go.", WAYS),
				leave_at: asText("Leave at this local time, as 2026-12-18T08:30."),
				arrive_by: asText("Arrive before this local time, as 2026-12-18T08:30."),
			},
			["to", "mode"],
		),
	},
	{ name: "departures", description: "The next departures of public transport at a stop or around a place, by line, with real-time delays and the network's disruption messages (Transitous).", parameters: schema({ at: asText(`A stop's name, or ${PLACE}`) }, ["at"]) },
	{ name: "shared_vehicles", description: "Shared bikes, scooters, mopeds and cars, at stations and in the street, within 500 m of a place (the operators' feeds through Transitous). Shown on the map.", parameters: schema({ near: asText(`${PLACE} Default: here.`) }) },
	{ name: "traffic", description: "Traffic incidents (accidents, roadworks, closures, jams) within about 5 km of a place (TomTom).", parameters: schema({ near: asText(`${PLACE} Default: here.`) }) },
	{
		name: "reach",
		description: "How far one gets from a place in a number of minutes, by car, on foot, by bike or by public transport; shown on the map.",
		parameters: schema({ from: asText(`${PLACE} Default: here.`), minutes: asInteger("From 5 to 60."), mode: asText("How to go.", WAYS) }, ["minutes", "mode"]),
	},
	{ name: "saved_places", description: "The person's saved places: home, work, favourites, and where the car is parked.", parameters: schema() },
	{
		name: "weather",
		description:
			"Shows the person the weather of a place, from AccuWeather, in the app: what it is like now, with a row that opens the next hours and days. You are not told its figures: AccuWeather's terms keep them from AI models. Call it for any question about the weather, rain, wind, temperature or what to wear.",
		parameters: schema({ place: asText(`${PLACE} Default: here.`) }),
	},
	{ name: "show_on_map", description: "Move the map to a place.", parameters: schema({ place: asText(PLACE), zoom: asInteger("From 3 (a country) to 18 (a building). Default 16.") }, ["place"]) },
];

/**
 * All the assistant learns of a weather it asked for: that the person sees it. It takes the name the app had for the
 * place and nothing of AccuWeather's, whose terms keep its data, and what is drawn from it, from any AI model.
 */
export const skyShown = (asked: string | null): { shown: true; place: string; note: string } => ({
	shown: true,
	place: asked ?? "the point asked for",
	note: "The weather of this place is on the person's screen, with a row that opens the hours and days to come. Its figures were not given to you: do not state or guess them.",
});

export const SCHEMAS = TOOLS.map((t) => ({ type: "function", name: t.name, description: t.description, parameters: t.parameters }));

/** The conversation sent: the last [most] questions and what followed them. */
export function kept(input: unknown[], most = 10): unknown[] {
	const questions = input.flatMap((item, i) => ((item as { role?: unknown } | null)?.role === "user" ? [i] : []));
	return questions.length <= most ? input : input.slice(questions[questions.length - most]);
}

export type Args = Record<string, unknown>;

export function argumentsOf(text: string): Args {
	try {
		const value: unknown = JSON.parse(text);
		return value !== null && typeof value === "object" && !Array.isArray(value) ? (value as Args) : {};
	} catch {
		return {};
	}
}

/** `2026-12-18T08:30`, local. */
export function moment(text: string | null): number | null {
	const m = text ? /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/.exec(text) : null;
	if (!m) return null;
	const t = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5])).getTime();
	return Number.isFinite(t) ? t : null;
}
