import { describe, expect, it } from "vite-plus/test";
import asked from "../../../testdata/relay.json";
import { passes } from "../../src/rules.ts";

// What the phone app asks through a site (testdata/relay.json), held against a site that draws every map: it passes on
// the same, and more.

describe("what the phone app asks through a site", () => {
	it("is passed on by a site that draws every map, down to each parameter", () => {
		expect(asked.filter((one) => !passes(one.door, one.method, one.path, one.query)).map((one) => `${one.method} ${one.door}/${one.path}?${one.query.join("&")}`)).toEqual([]);
	});

	it("is not what a parameter more would be", () => {
		for (const one of asked) expect(passes(one.door, one.method, one.path, [...one.query, "anything"]), `${one.door}/${one.path}`).toBe(false);
	});

	it("leaves out what the other maps are drawn with, which such a site passes on to its own pages", () => {
		// The same a site that draws Mapbox's map alone refuses (test/open/relay.test.ts).
		expect(passes("here", "GET", "base/12/2043/1455/jpeg", ["style", "size", "scale", "lang"])).toBe(true);
		expect(passes("tomtom", "GET", "maps/orbis/map-display/tile/12/2043/1455.pbf", ["apiVersion"])).toBe(true);
		expect(passes("tomtom", "GET", "maps/orbis/assets/styles/0.*/style.json", ["apiVersion", "map"])).toBe(true);
		expect(passes("esri", "GET", "style/navigation", ["language"])).toBe(true);
		expect(passes("esri", "GET", "ibasemaps-api/arcgis/rest/services/World_Imagery/MapServer/tile/12/1455/2043")).toBe(true);
		// A phone built to ask through a site draws Mapbox's map alone, with the token of its build.
		expect(asked.filter((one) => /^style\/|map-display|\/assets\/|\/jpeg$|World_Imagery|\/resources\//.test(one.path)).map((one) => `${one.door}/${one.path}`)).toEqual([]);
	});
});
