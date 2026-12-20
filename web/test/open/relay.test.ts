import { describe, expect, it } from "vite-plus/test";
import asked from "../../../testdata/relay.json";
import { passes } from "../../src/rules.ts";

// What the phone app asks through a site, one request of each kind with every parameter it may carry, as its own tests
// wrote it down (testdata/relay.json, app/src/test/java/org/beyondmaps/RelayTest.kt): held here against what a site open
// to all passes on.

/** The names a key travels under: the app sends none, and the site would drop them. */
const KEYS = ["access_token", "apikey", "key", "token"];

const kind = (one: { door: string; path: string }) => `${one.door}/${one.path.replace(/\d+/g, "N")}`;

describe("what the phone app asks through a site", () => {
	it("is a list worth holding", () => {
		expect(asked.length).toBeGreaterThan(45);
		expect(new Set(asked.map((one) => one.door))).toEqual(new Set(["mapbox", "here", "tomtom", "esri", "yelp", "tripadvisor", "accuweather", "grok"]));
	});

	it("is passed on by a site that draws Mapbox's map alone, down to each parameter", () => {
		expect(asked.filter((one) => !passes(one.door, one.method, one.path, one.query)).map((one) => `${one.method} ${one.door}/${one.path}?${one.query.join("&")}`)).toEqual([]);
	});

	it("names no key", () => {
		expect(asked.flatMap((one) => one.query.filter((name) => KEYS.includes(name.toLowerCase())).map((name) => `${one.door}/${one.path}?${name}`))).toEqual([]);
	});

	it("reads what the other makers know in the tiles of their maps, and draws none of those maps", () => {
		// The places and what is around a point, the heights, HERE's lines of public transport, TomTom's traffic.
		expect(asked.filter((one) => /^(?:omv|base)\/|\/tile\/\d/.test(one.path)).map(kind)).toEqual([
			"esri/basemaps-api/arcgis/rest/services/World_Basemap_vN/VectorTileServer/tile/N/N/N.pbf",
			"esri/basemaps-api/arcgis/rest/services/World_Places_vN/VectorTileServer/tile/N/N/N.pbf",
			"here/base/N/N/N/png",
			"here/omv/N/N/N",
			"tomtom/maps/orbis/display/hillshade/tile/N/N/N",
			"tomtom/maps/orbis/display/vector/tile/N/N/N",
			"tomtom/maps/orbis/traffic/flow/vector/tile/N/N/N",
		]);
		// What a map of theirs is drawn with is cut from the rules of such a site: asked there, it would find nothing.
		expect(passes("here", "GET", "base/12/2043/1455/jpeg", ["style", "size", "scale", "lang"])).toBe(false);
		expect(passes("tomtom", "GET", "maps/orbis/map-display/tile/12/2043/1455.pbf", ["apiVersion"])).toBe(false);
		expect(passes("tomtom", "GET", "maps/orbis/assets/styles/0.*/style.json", ["apiVersion", "map"])).toBe(false);
		expect(passes("esri", "GET", "style/navigation", ["language"])).toBe(false);
		expect(passes("esri", "GET", "ibasemaps-api/arcgis/rest/services/World_Imagery/MapServer/tile/12/1455/2043")).toBe(false);
	});
});
