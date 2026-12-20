import { createMemo, createRoot, createSignal } from "solid-js";
import { PointLookup } from "./data/ground.ts";
import { type Door, ServiceError } from "./data/http.ts";
import { RouteRepository } from "./data/directions.ts";
import { PlaceRepository } from "./data/repository.ts";
import { IndoorPlans } from "./data/indoor.ts";
import { Reviews } from "./data/reviews.ts";
import { Transitous, type TransitWords } from "./data/transit.ts";
import { Weather } from "./data/weather.ts";
import { settings } from "./state/settings.ts";
import { language, say } from "./words.ts";

/** The services, asked in the language of the app. Made anew when it changes: what they remember is in the one before. */
export const graph = createRoot(() =>
	createMemo(() => {
		const spoken = language();
		const words: TransitWords = {
			walkTo: (place) => say("walk_to", place),
			take: (line, towards, from) => (towards === null ? say("take_line", line, from) : say("take_line_towards", line, towards, from)),
			arriveAt: (place) => say("arrive_at", place),
			get start() {
				return say("start_point");
			},
			get destination() {
				return say("destination");
			},
		};
		const transit = new Transitous(spoken, words);
		return { places: new PlaceRepository(spoken), transit, routes: new RouteRepository(transit, words), reviews: new Reviews(spoken), points: new PointLookup(spoken), indoor: new IndoorPlans(), weather: new Weather(spoken, () => settings().units === "Imperial") };
	}),
);

/** What the server says of the map: Mapbox's public token, and the services that have a key there. */
interface MapAccess {
	token: string | null;
	services: Door[];
}

const [access, setAccess] = createSignal<MapAccess | null>(null);
/** Null until the server has answered. */
export const mapAccess = access;

/** Whether this site's server has a key for the weather. Without one, nothing of it is shown and nobody is asked. */
export const hasWeather = (): boolean => access()?.services.includes("accuweather") ?? false;

/**
 * Whether another maker than Mapbox has places to add to its map: they are read in the tiles of that maker's own map,
 * whether or not the site draws it. Without one there is nothing to ask, and nothing to switch on.
 */
export const hasOtherPlaces = (): boolean => access()?.services.some((door) => door === "here" || door === "tomtom" || door === "esri") ?? false;

export async function openMaps(): Promise<MapAccess> {
	let response: Response;
	try {
		response = await fetch("/api/v1/map");
	} catch {
		throw new ServiceError("Offline", "Mapbox");
	}
	if (response.status === 429) {
		// A public site has drawn all the maps it may this month, or today; or this visitor theirs of the day.
		const said = (await response.json().catch(() => null)) as { error?: string } | null;
		throw new ServiceError(said?.error === "over_allowance" ? "OverAllowance" : said?.error === "over_day" ? "OverDay" : "RateLimited", "Mapbox");
	}
	if (!response.ok) throw new ServiceError(response.status === 401 ? "Forbidden" : "ServerError", "Mapbox");
	const answer = (await response.json()) as MapAccess;
	setAccess(answer);
	return answer;
}
