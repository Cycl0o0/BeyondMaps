import { indoorQuery, isIndoorArea } from "../shared/indoor.ts";
import type { MapMaker, Product } from "../shared/products.ts";
import { site } from "../shared/site.ts";

/**
 * What can be asked of the map services through this server: what the apps ask for, and nothing more. A request is
 * known by its service, its method, its path and the names of its parameters. One that is not written here is refused
 * before it costs anything: a parameter the apps never send may be the one a service bills more for.
 */

export type Service = "mapbox" | "here" | "tomtom" | "esri" | "yelp" | "tripadvisor" | "accuweather" | "transitous" | "valhalla" | "overpass" | "grok";

export interface Rule {
	method: "GET" | "POST";
	/** What follows `/api/maps/<service>/`. */
	path: RegExp;
	to: (m: RegExpExecArray) => string;
	/** The parameters the apps send with it, by name: no other is taken, nor one of them twice unless marked (`via*`). None when absent. */
	query?: string;
	/** What a parameter may say, where the apps only ever say this. */
	only?: Record<string, RegExp | ((value: string) => boolean)>;
	/** The parameters it cannot go without: what it asks for is another thing when they are left out. */
	needs?: string;
	/**
	 * What is sent on in place of what the apps write, where a service takes at length what they say in a word: null
	 * for a name that is not sent on. The site writes it, so that it says nothing else, and so that the apps need not
	 * put in an address what guards a site may hold for an attack and stop.
	 */
	sends?: (query: URLSearchParams) => Record<string, string | null>;
	/** The parameter that says how many are asked for, each of which counts: what is counted is what is sent on. */
	many?: { name: string; most: number };
	/** What it counts for: fixed, or told by what is asked. */
	product: Product | ((query: URLSearchParams) => Product);
	/** How many a body asks for; one when absent. */
	cost?: (body: unknown) => number;
	/** How many an answer gives, where the service counts what it gives and not what was asked for: the rest is given back. */
	came?: (answer: unknown) => number;
	/** Seconds the browser may keep the answer. */
	keep?: number;
	/** Its answer names photos, which go by this server too. */
	photos?: true;
	/** Its answer is written while it is read: passed on as it comes, its key looked for piece by piece. */
	stream?: true;
	/** What the request may be, whatever the browser sent. */
	shape?: (body: unknown) => unknown;
	/** The same where anyone may ask (a public site): what the app sends, and nothing more. */
	open?: (body: unknown) => unknown;
	/** What only a drawn map needs of this maker: known only where the site draws that map (`maps` in site.json). */
	map?: MapMaker;
	/** A tile, or what a map is drawn with: asked by the dozen, and counted as such for a visitor's haste. */
	tile?: true;
}

/** Topo's model, the only one the key is used for, and nothing kept at xAI. */
const GROK_MODEL = "grok-4.20-0309-non-reasoning";
/** How long an answer a visitor of a public site may be written, which is paid by the word. */
const GROK_WORDS_OPEN = 1_000;

const record = (value: unknown): Record<string, unknown> => (typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : {});
const text = (value: unknown): value is string => typeof value === "string";

export const list = (value: unknown, key: string): unknown[] => {
	const found = record(value)[key];
	return Array.isArray(found) ? found : [];
};

/**
 * What a visitor may ask of Topo: a conversation in words, and the tools the app answers itself. Pictures and files,
 * which xAI would fetch and bill, the tools it would run on its own, and anything else the app does not send are left
 * out.
 */
function topoOpen(body: unknown): unknown {
	const given = record(body);
	const input = list(given, "input").flatMap((item): unknown[] => {
		const i = record(item);
		if (text(i.role) && ["system", "user", "assistant"].includes(i.role) && text(i.content)) {
			return [{ role: i.role, content: i.content }];
		}
		if (i.type === "function_call" && text(i.call_id) && text(i.name) && text(i.arguments)) {
			return [{ type: i.type, call_id: i.call_id, name: i.name, arguments: i.arguments }];
		}
		return i.type === "function_call_output" && text(i.call_id) && text(i.output) ? [{ type: i.type, call_id: i.call_id, output: i.output }] : [];
	});
	const tools = list(given, "tools").flatMap((tool): unknown[] => {
		const t = record(tool);
		return t.type === "function" && text(t.name) && text(t.description) && typeof t.parameters === "object" && t.parameters !== null ? [{ type: t.type, name: t.name, description: t.description, parameters: t.parameters }] : [];
	});
	return { input, tools, parallel_tool_calls: given.parallel_tool_calls === true, model: GROK_MODEL, store: false, stream: true, max_output_tokens: GROK_WORDS_OPEN };
}

const number = (value: unknown): value is number => typeof value === "number" && Number.isFinite(value);

/** A stop of a way asked of Esri, as the apps write one: `lon,lat`. From two to twelve make a way. */
const STOP = "-?\\d{1,3}(?:\\.\\d{1,8})?,-?\\d{1,2}(?:\\.\\d{1,8})?";
const STOPS = new RegExp(`^${STOP}(?:;${STOP}){1,11}$`);

/** Esri's way of walking, as `retrieveTravelModes` gives it: it is only taken whole (EsriRouting.WALKING). */
const WALKING = {
	attributeParameterValues: [
		{ attributeName: "WalkTime", parameterName: "Walking Speed (km/h)", value: 5 },
		{ attributeName: "Avoid Private Roads", parameterName: "Restriction Usage", value: "AVOID_MEDIUM" },
		{ attributeName: "Avoid Roads Unsuitable for Pedestrians", parameterName: "Restriction Usage", value: "AVOID_HIGH" },
		{ attributeName: "Preferred for Pedestrians", parameterName: "Restriction Usage", value: "PREFER_LOW" },
		{ attributeName: "Walking", parameterName: "Restriction Usage", value: "PROHIBITED" },
	],
	description: "Follows paths and roads that allow pedestrian traffic and finds solutions that optimize travel time. The walking speed is set to 5 kilometers per hour.",
	distanceAttributeName: "Kilometers",
	id: "caFAgoThrvUpkFBW",
	impedanceAttributeName: "WalkTime",
	name: "Walking Time",
	restrictionAttributeNames: ["Avoid Private Roads", "Avoid Roads Unsuitable for Pedestrians", "Preferred for Pedestrians", "Walking"],
	simplificationTolerance: 2,
	simplificationToleranceUnits: "esriMeters",
	timeAttributeName: "WalkTime",
	type: "WALK",
	useHierarchy: true,
	uturnAtJunctions: "esriNFSBAllowBacktrack",
};

/**
 * A way as Esri takes it, written from the points the apps send: each a stop with a name, or its directions say
 * "Location 2", all of one way. Written by whoever asks, stops told apart by another name would make several ways, each
 * of which is billed, and given as an address Esri would go and find them.
 */
function esriWay(query: URLSearchParams): Record<string, string> {
	const french = query.get("directionsLanguage") === "fr";
	const stops = (query.get("stops") ?? "").split(";");
	const name = (i: number): string => (i === 0 ? (french ? "votre départ" : "your start") : i === stops.length - 1 ? (french ? "votre destination" : "your destination") : french ? `l'étape ${i}` : `stop ${i}`);
	const features = stops.map((stop, i) => {
		const [x, y] = stop.split(",").map(Number);
		return { geometry: { x, y }, attributes: { Name: name(i) } };
	});
	return { stops: JSON.stringify({ features }), ...(query.has("travelMode") ? { travelMode: JSON.stringify(WALKING) } : {}) };
}

/** A search as the apps ask TomTom for one: so many places, for these words, around here. */
function tomtomSearch(body: unknown): unknown {
	const given = record(body);
	const kept = (name: string) => (Object.keys(record(given[name])).length > 0 ? { [name]: given[name] } : {});
	return { maxResults: Math.min(Math.max(1, Math.trunc(Number(given.maxResults)) || 10), 100), ...(text(given.query) ? { query: given.query.slice(0, 200) } : {}), ...kept("origin"), ...kept("preferences"), ...kept("filters") };
}

/** The line HERE is asked about, point by point, as long as the apps make it. */
function trace(body: unknown): unknown {
	const line = list(body, "trace").flatMap((point) => {
		const { lat, lng } = record(point);
		return number(lat) && number(lng) ? [{ lat, lng }] : [];
	});
	return { trace: line.slice(0, 3_000) };
}

/** What the app may ask Valhalla to weigh, by how one goes. */
const VALHALLA: Record<string, readonly string[]> = { auto: ["use_tolls", "use_highways", "use_ferry"], pedestrian: [], bicycle: ["bicycle_type", "use_roads", "use_living_streets", "use_hills", "avoid_bad_surfaces"] };

/** A way as the app asks Valhalla for one, whose server volunteers run: these stops, by car, on foot or by bike, and no more of its work than that. */
function valhallaWay(body: unknown): unknown {
	const given = record(body);
	const costing = text(given.costing) && Object.hasOwn(VALHALLA, given.costing) ? given.costing : "auto";
	const asked = record(record(given.costing_options)[costing]);
	const options = Object.fromEntries(VALHALLA[costing]!.filter((name) => number(asked[name]) || text(asked[name])).map((name) => [name, asked[name]]));
	const locations = list(given, "locations")
		.flatMap((point) => {
			const { lat, lon } = record(point);
			return number(lat) && number(lon) ? [{ lat, lon }] : [];
		})
		.slice(0, 12);
	return {
		locations,
		costing,
		...(Object.keys(options).length > 0 ? { costing_options: { [costing]: options } } : {}),
		units: given.units === "miles" ? "miles" : "kilometers",
		...(text(given.language) && /^[A-Za-z-]{2,12}$/.test(given.language) ? { language: given.language } : {}),
		...(given.alternates === 2 && locations.length === 2 ? { alternates: 2 } : {}),
	};
}

/** The points whose height is asked for: the body is these, and what they count for is their number. */
const points = (body: unknown): unknown[] => list(body, "coordinates").filter((p) => Array.isArray(p) && p.length === 2 && p.every((v) => typeof v === "number" && Number.isFinite(v)));

const same = (host: string) => (m: RegExpExecArray) => `https://${host}/${m[0]}`;
const Z = "\\d{1,2}/\\d{1,8}/\\d{1,8}";
const COORDS = "-?[0-9.]+,-?[0-9.]+";
const TILES = 24 * 60 * 60;

const MAPBOX = same("api.mapbox.com");
const OVERPASS: Record<string, string> = {
	main: "https://overpass-api.de/api/interpreter",
	mailru: "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
	kumi: "https://overpass.kumi.systems/api/interpreter",
	coffee: "https://overpass.private.coffee/api/interpreter",
};
const TOMTOM = same("api.tomtom.com");
const TRANSITOUS = (m: RegExpExecArray) => `https://api.transitous.org/api/${m[0]}`;
const WEATHER = same("dataservice.accuweather.com");
/** A place as AccuWeather numbers it. */
const PLACE = "[A-Za-z0-9_-]{1,40}";
const ESRI_SEARCH = (m: RegExpExecArray) => `https://geocode-api.arcgis.com/arcgis/rest/services/World/GeocodeServer/${m[0]}`;
const ESRI_HEIGHT = (m: RegExpExecArray) => `https://elevation-api.arcgis.com/arcgis/rest/services/elevation-service/v1/elevation/${m[0]}`;
const ESRI_HOST = (m: RegExpExecArray) => `https://${m[1]}.arcgis.com/${m[2]}`;
/** The letters of a map, as a style names them: one or several, a range of characters. */
const LETTERS = "[A-Za-z0-9%,_-]{1,200}/\\d{1,5}-\\d{1,5}\\.pbf";
const PICTURES = "sprite(?:@2x)?\\.(?:json|png)";

const RULES: Record<Service, Rule[]> = {
	mapbox: [
		{ method: "GET", path: /^search\/searchbox\/v1\/forward$/, to: MAPBOX, query: "q language limit proximity bbox types auto_complete", product: "MapboxSearch" },
		{ method: "GET", path: /^search\/searchbox\/v1\/category\/[a-z_]{2,40}$/, to: MAPBOX, query: "language limit proximity bbox", product: "MapboxSearch" },
		{ method: "GET", path: /^search\/searchbox\/v1\/retrieve\/[A-Za-z0-9._~%:=-]{1,400}$/, to: MAPBOX, query: "language session_token attribute_sets", product: "MapboxRatings", photos: true },
		// Without `permanent`: what is found is not kept, which Mapbox bills apart.
		{ method: "GET", path: /^search\/geocode\/v6\/forward$/, to: MAPBOX, query: "q language limit autocomplete proximity", product: "MapboxGeocoding" },
		{ method: "GET", path: /^search\/geocode\/v6\/reverse$/, to: MAPBOX, query: "longitude latitude language", product: "MapboxGeocoding" },
		{ method: "GET", path: /^places\/v1\/details\/retrieve\/[A-Za-z0-9._~%:=-]{1,400}$/, to: MAPBOX, query: "language", product: "MapboxDetails", photos: true },
		{
			method: "GET", path: new RegExp(`^directions/v5/mapbox/(?:driving|driving-traffic|walking|cycling)/${COORDS}(?:;${COORDS}){1,11}$`), to: MAPBOX, product: "MapboxDirections",
			query: "alternatives geometries overview steps banner_instructions voice_instructions roundabout_exits voice_units language annotations enable_refresh exclude depart_at arrive_by bearings",
		},
		{ method: "GET", path: new RegExp(`^isochrone/v1/mapbox/(?:driving-traffic|walking|cycling)/${COORDS}$`), to: MAPBOX, query: "contours_minutes polygons denoise", product: "MapboxIsochrone" },
		{ method: "GET", path: new RegExp(`^v4/mapbox\\.mapbox-streets-v8,mapbox\\.mapbox-terrain-v2/tilequery/${COORDS}\\.json$`), to: MAPBOX, query: "radius limit dedupe", product: "MapboxAround" },
		// The places its map is drawn from, to leave those it knows to it (app/data/mapPlaces.ts): kept no longer than its own map would.
		{ method: "GET", path: new RegExp(`^v4/mapbox\\.mapbox-streets-v8-lite/${Z}\\.vector\\.pbf$`), to: MAPBOX, product: "MapboxTiles", keep: 12 * 60 * 60, tile: true },
	],
	here: [
		{ method: "GET", path: /^(autosuggest)$/, to: (m) => `https://${m[1]}.search.hereapi.com/v1/${m[1]}`, query: "at in q limit show lang", product: "HereSuggest" },
		{ method: "GET", path: /^(discover|browse)$/, to: (m) => `https://${m[1]}.search.hereapi.com/v1/${m[1]}`, query: "at in q categories limit lang", product: "HereSearch" },
		{ method: "GET", path: /^(revgeocode)$/, to: (m) => `https://${m[1]}.search.hereapi.com/v1/${m[1]}`, query: "at limit lang", product: "HereGeocoding" },
		{
			method: "GET", path: /^routes$/, to: () => "https://router.hereapi.com/v8/routes",
			query: "transportMode origin destination via* departureTime arrivalTime avoid[features] lang units return spans tolls[summaries] currency alternatives",
			only: { transportMode: /^(?:car|pedestrian|bicycle)$/ },
			// Only what goes on foot or by bike comes without traffic, which HERE counts apart.
			product: (q) => (q.get("transportMode") === "pedestrian" || q.get("transportMode") === "bicycle" ? "HereRoutesNoTraffic" : "HereRoutes"),
		},
		{ method: "GET", path: /^transit$/, to: () => "https://transit.router.hereapi.com/v8/routes", query: "origin destination return lang alternatives departureTime arrivalTime", product: "HereTransit" },
		{ method: "POST", path: /^import$/, to: () => "https://router.hereapi.com/v8/import", query: "transportMode return tolls[summaries] spans currency", only: { transportMode: /^car$/ }, product: "HereImport", shape: trace },
		// The tiles of its map are read for what they hold: the places and what is around a point, the lines of public
		// transport, the heights. They are passed on wherever its key is; its map itself is drawn only where the site says.
		{ method: "GET", path: new RegExp(`^omv/(${Z})$`), to: (m) => `https://vector.hereapi.com/v2/vectortiles/base/mc/${m[1]}/omv`, query: "content", only: { content: /^transit$/ }, product: "HereTiles", keep: TILES, tile: true },
		{ method: "GET", path: new RegExp(`^base/(${Z})/png$`), to: (m) => `https://maps.hereapi.com/v3/base/mc/${m[1]}/png`, query: "style size", only: { style: /^dem$/, size: /^256$/ }, needs: "style", product: "HereTiles", keep: TILES, tile: true },
		{
			method: "GET", path: new RegExp(`^base/(${Z})/jpeg$`), to: (m) => `https://maps.hereapi.com/v3/base/mc/${m[1]}/jpeg`, query: "style size scale lang",
			only: { style: /^explore\.satellite\.day$/, size: /^512$/, scale: /^2$/ }, product: "HereTiles", keep: TILES, map: "Here", tile: true,
		},
	],
	tomtom: [
		{ method: "POST", path: /^maps\/orbis\/places\/discover$/, to: TOMTOM, product: "TomTomSearch", shape: tomtomSearch },
		{ method: "GET", path: /^maps\/orbis\/places\/reverseGeocode$/, to: TOMTOM, query: "position", product: "TomTomGeocoding" },
		// Its routing of before Orbis, which also goes on foot and by bike.
		{
			method: "GET", path: new RegExp(`^routing/1/calculateRoute/${COORDS}(?::${COORDS}){1,11}/json$`), to: TOMTOM, product: "TomTomRoutes",
			query: "travelMode instructionsType language routeRepresentation maxAlternatives traffic computeTravelTimeFor departAt arriveAt avoid* sectionType*",
			only: { travelMode: /^(?:car|pedestrian|bicycle)$/ },
		},
		{ method: "GET", path: /^maps\/orbis\/traffic\/incidents\/details$/, to: TOMTOM, query: "bbox language", product: "TomTomIncidents" },
		{ method: "GET", path: new RegExp(`^maps/orbis/traffic/flow/vector/tile/${Z}$`), to: TOMTOM, query: "apiVersion", product: "TomTomTraffic", keep: 60, tile: true },
		// Read as HERE's are: the places and what is around a point, the heights.
		{ method: "GET", path: new RegExp(`^maps/orbis/display/(?:vector|hillshade)/tile/${Z}$`), to: TOMTOM, product: "TomTomTiles", keep: TILES, tile: true },
		// Its map, and what its style names: the tiles, the pictures, the letters.
		{ method: "GET", path: new RegExp(`^maps/orbis/map-display/tile/(?:satellite/)?${Z}\\.(?:pbf|jpg)$`), to: TOMTOM, query: "apiVersion", product: "TomTomTiles", keep: TILES, map: "TomTom", tile: true },
		{
			method: "GET", path: new RegExp(`^maps/orbis/assets/(?:styles/0\\.\\*/style\\.json|sprites/[0-9.-]{3,20}/${PICTURES}|fonts/[0-9.-]{3,20}/${LETTERS})$`), to: TOMTOM, query: "apiVersion map",
			only: { map: /^basic_street-(?:light|dark|satellite)$/ }, product: "TomTomTiles", keep: TILES, map: "TomTom", tile: true,
		},
	],
	esri: [
		// What is found is not kept (`forStorage`), which Esri bills apart.
		{ method: "GET", path: /^findAddressCandidates$/, to: ESRI_SEARCH, query: "f outFields maxLocations langCode SingleLine location searchExtent category", only: { f: /^json$/ }, many: { name: "maxLocations", most: 20 }, product: "EsriGeocoding" },
		{ method: "GET", path: /^reverseGeocode$/, to: ESRI_SEARCH, query: "f location langCode featureTypes", only: { f: /^json$/ }, product: "EsriGeocoding" },
		// One way from a stop to the next, in the order they are given.
		{
			method: "GET", path: /^solve$/, to: () => "https://route-api.arcgis.com/arcgis/rest/services/World/Route/NAServer/Route_World/solve", product: "EsriRoutes",
			query: "f stops returnDirections returnRoutes returnStops outputLines outSR directionsLanguage directionsLengthUnits directionsOutputType startTime travelMode",
			only: { f: /^json$/, stops: STOPS, travelMode: /^walk$/, directionsLanguage: /^(?:fr|en)$/ }, needs: "stops", sends: esriWay,
		},
		{ method: "GET", path: /^at-point$/, to: ESRI_HEIGHT, query: "lon lat", product: "EsriElevation" },
		{ method: "POST", path: /^at-many-points$/, to: ESRI_HEIGHT, product: "EsriElevation", shape: (body) => ({ f: "json", coordinates: points(body) }), cost: (body) => points(body).length },
		// Read as HERE's are: what is around a point in the tiles of its map, the places in those of its places.
		{ method: "GET", path: new RegExp(`^(basemaps-api)/(arcgis/rest/services/World_(?:Basemap|Places)_v2/VectorTileServer/tile/${Z}\\.pbf)$`), to: ESRI_HOST, product: "EsriTiles", keep: TILES, tile: true },
		// Its map, and what its style names: the pictures from above, the letters, the pictures of its signs.
		{ method: "GET", path: /^style\/(navigation|navigation-night|imagery)$/, to: (m) => `https://basemapstyles-api.arcgis.com/arcgis/rest/services/styles/v2/styles/arcgis/${m[1]}`, query: "language", product: "EsriTiles", map: "Esri" },
		{ method: "GET", path: new RegExp(`^(ibasemaps-api)/(arcgis/rest/services/World_Imagery/MapServer/tile/${Z})$`), to: ESRI_HOST, product: "EsriTiles", keep: TILES, map: "Esri", tile: true },
		{ method: "GET", path: new RegExp(`^(basemaps-api)/(arcgis/rest/services/World_Basemap_v2/VectorTileServer/resources/fonts/${LETTERS})$`), to: ESRI_HOST, product: "EsriTiles", keep: TILES, map: "Esri", tile: true },
		{ method: "GET", path: new RegExp(`^(cdn)/(sharing/rest/content/items/[0-9a-f]{32}/resources/sprites/${PICTURES})$`), to: ESRI_HOST, product: "EsriTiles", keep: TILES, map: "Esri", tile: true },
	],
	// The weather. The browser keeps each answer as long as the app does (data/Weather.kt): a place's number thirteen days,
	// within the two weeks AccuWeather allows, and its weather an hour at most.
	accuweather: [
		{ method: "GET", path: /^locations\/v1\/cities\/geoposition\/search$/, to: WEATHER, query: "q language", product: "AccuWeather", keep: 13 * 24 * 60 * 60 },
		{ method: "GET", path: new RegExp(`^currentconditions/v1/${PLACE}$`), to: WEATHER, query: "details language", product: "AccuWeather", keep: 20 * 60 },
		{ method: "GET", path: new RegExp(`^forecasts/v1/hourly/12hour/${PLACE}$`), to: WEATHER, query: "metric language", product: "AccuWeather", keep: 30 * 60 },
		{ method: "GET", path: new RegExp(`^forecasts/v1/daily/5day/${PLACE}$`), to: WEATHER, query: "metric details language", product: "AccuWeather", keep: 60 * 60 },
	],
	transitous: [
		{ method: "GET", path: /^v6\/plan$/, to: TRANSITOUS, query: "fromPlace toPlace numItineraries time arriveBy maxPreTransitTime maxPostTransitTime language", product: "Transitous" },
		{ method: "GET", path: /^v6\/stoptimes$/, to: TRANSITOUS, query: "center stopId radius n language", product: "Transitous" },
		{ method: "GET", path: /^v6\/trip$/, to: TRANSITOUS, query: "tripId language", product: "Transitous" },
		{ method: "GET", path: /^v6\/map\/trips$/, to: TRANSITOUS, query: "zoom min max startTime endTime precision language", product: "Transitous" },
		{ method: "GET", path: /^v1\/map\/stops$/, to: TRANSITOUS, query: "min max language", product: "Transitous" },
		{ method: "GET", path: /^v1\/one-to-all$/, to: TRANSITOUS, query: "one maxTravelTime time language", product: "Transitous" },
		{ method: "GET", path: /^v1\/rentals$/, to: TRANSITOUS, query: "min max point radius withZones language", product: "Transitous" },
	],
	valhalla: [{ method: "POST", path: /^route$/, to: () => "https://valhalla1.openstreetmap.de/route", product: "Valhalla", shape: valhallaWay }],
	// OpenStreetMap's plans inside buildings, from Overpass's public servers: the main one, then others when it is full.
	overpass: [
		{
			method: "GET", path: /^(main|mailru|kumi|coffee)$/, to: (m) => OVERPASS[m[1]!]!, query: "area", only: { area: isIndoorArea }, needs: "area",
			sends: (query) => ({ area: null, data: indoorQuery(query.get("area") ?? "") }), product: "Overpass", keep: 24 * 60 * 60,
		},
	],
	grok: [
		{
			method: "POST", path: /^v1\/responses$/, to: () => "https://api.x.ai/v1/responses", product: "Grok", stream: true,
			shape: (body) => ({ ...record(body), model: GROK_MODEL, store: false, stream: true }),
			open: topoOpen,
		},
	],
	yelp: [
		{ method: "GET", path: /^businesses\/search$/, to: same("api.yelp.com/v3"), query: "term latitude longitude radius limit locale", product: "YelpReviews", photos: true },
		{ method: "GET", path: /^businesses\/[A-Za-z0-9_-]{4,120}\/reviews$/, to: same("api.yelp.com/v3"), query: "limit sort_by locale", product: "YelpReviews", photos: true },
	],
	tripadvisor: [
		// Each place counts, and each page of reviews; what does not come is given back.
		{
			method: "GET", path: /^search$/, to: () => "https://terra.tripadvisor.com/api/locations/search", query: "version locale country_code postal_code geo_name query search_type category size",
			many: { name: "size", most: 10 }, came: (answer) => list(answer, "data").length, product: "TripadvisorContent",
		},
		{
			method: "GET", path: /^nearby$/, to: () => "https://terra.tripadvisor.com/api/locations/nearby", query: "version locale lat lon radius unit sort category size",
			many: { name: "size", most: 10 }, came: (answer) => list(answer, "data").length, product: "TripadvisorContent",
		},
		{ method: "GET", path: /^(\d{1,12})$/, to: (m) => `https://terra.tripadvisor.com/api/locations/${m[1]}`, query: "version locale", product: "TripadvisorContent" },
		{ method: "GET", path: /^(\d{1,12}\/reviews)$/, to: (m) => `https://terra.tripadvisor.com/api/locations/${m[1]}`, query: "version language size", only: { size: /^\d{1,2}$/ }, product: "TripadvisorContent" },
	],
};

/** Parameters a key travels in: never taken from the browser. */
export const KEYS = ["access_token", "apikey", "key", "token"];

const taken = new WeakMap<Rule, Map<string, boolean>>();

/** The names a rule takes, with whether each may come more than once. */
function namesOf(rule: Rule): Map<string, boolean> {
	let names = taken.get(rule);
	if (names === undefined) {
		names = new Map((rule.query ?? "").split(" ").filter((name) => name !== "").map((name) => (name.endsWith("*") ? [name.slice(0, -1), true] : [name, false])));
		taken.set(rule, names);
	}
	return names;
}

/** Whether a rule takes these parameters: each is one the apps send, once, and says what they say. A key is not looked at: it is left behind. */
export function takes(rule: Rule, query: URLSearchParams): boolean {
	const names = namesOf(rule);
	const seen = new Set<string>();
	for (const [name, value] of query) {
		if (KEYS.includes(name.toLowerCase())) {
			continue;
		}
		const again = names.get(name);
		if (again === undefined || (seen.has(name) && !again)) {
			return false;
		}
		seen.add(name);
		const only = rule.only?.[name];
		if (only !== undefined && !(typeof only === "function" ? only(value) : only.test(value))) {
			return false;
		}
	}
	return needed(rule).every((name) => seen.has(name));
}

const needed = (rule: Rule): string[] => (rule.needs ?? "").split(" ").filter((name) => name !== "");

/**
 * What is written in code where it need not be, or would mean something else further on: a letter, a digit, a dot, a
 * slash, a percent. A path means one thing here, however it is spelled.
 */
const RESPELLED = /\.\.|%(?![0-9a-f]{2})|%(?:2[def]|3\d|[46][1-9a-f]|[57][\da]|5[cf]|7e|25|00)/i;

/** The rules a path answers to at a door: none for what only a map the site does not draw needs, nor for a path that is respelled. */
export function rulesFor(service: string, path: string): Rule[] {
	if (!Object.hasOwn(RULES, service) || RESPELLED.test(path)) {
		return [];
	}
	return RULES[service as Service].filter((rule) => rule.path.test(path) && (rule.map === undefined || site.maps.includes(rule.map)));
}

/** Whether a request is one the site passes on, parameters and all. */
export const knows = (service: string, method: string, path: string, query: URLSearchParams): boolean => rulesFor(service, path).some((rule) => rule.method === method && takes(rule, query));

/**
 * Whether a request is one the site passes on, by the names of its parameters: what the apps hold their own requests
 * against (testdata/relay.json, test/logic/asked.test.ts).
 */
export function passes(service: string, method: string, path: string, names: readonly string[] = []): boolean {
	const fits = (rule: Rule) =>
		names.every((name, n) => {
			const again = namesOf(rule).get(name);
			return again === true || (again === false && names.indexOf(name) === n);
		});
	return rulesFor(service, path).some((rule) => rule.method === method && fits(rule) && needed(rule).every((name) => names.includes(name)));
}
