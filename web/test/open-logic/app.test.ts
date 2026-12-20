// The app of a public site (vitest.config.ts): what a visitor keeps stays in their browser, and it draws the maps the site draws.
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";

/** What the browser keeps, and who listens to its other windows. */
const kept = new Map<string, string>();
let heard: ((event: { key: string | null }) => void)[];
let asked: ReturnType<typeof vi.fn>;

beforeEach(() => {
	kept.clear();
	heard = [];
	asked = vi.fn(async () => new Response("{}"));
	// Each test is a page opened anew.
	vi.resetModules();
	vi.stubGlobal("localStorage", { getItem: (key: string) => kept.get(key) ?? null, setItem: (key: string, value: string) => void kept.set(key, value), removeItem: (key: string) => void kept.delete(key) });
	vi.stubGlobal("addEventListener", (type: string, then: (event: { key: string | null }) => void) => void (type === "storage" && heard.push(then)));
	vi.stubGlobal("fetch", asked);
});

afterEach(() => vi.unstubAllGlobals());

const open = async () => {
	const vault = await import("../../app/state/vault.ts");
	const places = await import("../../app/state/places.ts");
	vault.keepHere();
	return { vault, places, written: () => (JSON.parse(kept.get("places") ?? '{"places":[]}') as { v: number; places: { id: string; name: string; role: string }[] }).places };
};

describe("the places a visitor keeps", () => {
	it("stay in their browser, as they are, and nothing of them is sent", async () => {
		const { vault, places, written } = await open();
		expect(vault.vaultState()).toEqual({ is: "open" });
		expect(places.allPlaces()).toEqual([]);
		places.savePlace(places.newPlace({ name: "Halle des Perséides", position: { lat: 46.118, lon: -0.4298 }, role: "Home" }));
		places.savePlace(places.newPlace({ name: "Quai des Syzygies", position: { lat: 46.1172, lon: -0.4301 } }));
		expect(written().map((p) => [p.name, p.role])).toEqual([["Halle des Perséides", "Home"], ["Quai des Syzygies", "Favorite"]]);
		// One removed is gone: there is no phone to tell of it.
		places.removePlace(written()[1]!.id);
		expect(written().map((p) => p.name)).toEqual(["Halle des Perséides"]);
		expect(kept.get("vault/places")).toBeUndefined();
		expect(asked).not.toHaveBeenCalled();
	});

	it("are there again when the page is opened anew, and follow another window of the same browser", async () => {
		const first = await open();
		first.places.savePlace(first.places.newPlace({ name: "Halle des Perséides", position: { lat: 46.118, lon: -0.4298 } }));
		vi.resetModules();
		const { places } = await open();
		expect(places.allPlaces().map((p) => p.name)).toEqual(["Halle des Perséides"]);
		// Another window adds one.
		kept.set("places", JSON.stringify({ v: 1, places: [...JSON.parse(kept.get("places")!).places, { id: "b", name: "Passage du Halo", position: { lat: 46.119, lon: -0.431 }, created: 1 }] }));
		for (const then of heard) then({ key: "places" });
		expect(places.allPlaces().map((p) => p.name)).toEqual(["Halle des Perséides", "Passage du Halo"]);
		// What is not written as this page writes it is not taken for places.
		kept.set("places", "not ours");
		for (const then of heard) then({ key: "places" });
		expect(places.allPlaces()).toHaveLength(2);
	});
});

describe("the maps of a public site", () => {
	it("are those it says it draws, whatever was chosen before", async () => {
		kept.set("settings", JSON.stringify({ base: "Here", theme: "Dark" }));
		const { BASES, settings } = await import("../../app/state/settings.ts");
		expect(BASES).toEqual(["Mapbox"]);
		expect(settings().base).toBe("Mapbox");
		expect(settings().theme).toBe("Dark");
		// The colors are the site's until others are chosen.
		expect(settings().palette).toBe("teal");
	});

	it("have the places the other makers know added to them, read in tiles the site passes on", async () => {
		const { placesWithin } = await import("../../app/data/mapPlaces.ts");
		const area = { south: 46.117, west: -0.431, north: 46.119, east: -0.428 };
		// With Mapbox's places alone, there is nothing to add to its own map.
		expect(await placesWithin(area, ["mapbox", "yelp"], "en", new AbortController().signal)).toEqual({ places: [], mapbox: [] });
		expect(asked).not.toHaveBeenCalled();
		// It is the map that is Mapbox's alone here, not what is known of the places on it.
		await placesWithin(area, ["mapbox", "here", "tomtom", "esri"], "en", new AbortController().signal);
		const doors = new Set(asked.mock.calls.map(([address]) => String(address).split("/")[3]));
		expect(doors).toEqual(new Set(["mapbox", "here", "tomtom", "esri"]));
	});

	it("offer those places only where a site has a key of another maker", async () => {
		const { hasOtherPlaces, openMaps } = await import("../../app/graph.ts");
		expect(hasOtherPlaces()).toBe(false);
		asked.mockImplementation(async () => Response.json({ token: "pk.public", services: ["mapbox", "yelp", "accuweather"] }));
		await openMaps();
		expect(hasOtherPlaces()).toBe(false);
		asked.mockImplementation(async () => Response.json({ token: "pk.public", services: ["mapbox", "esri"] }));
		await openMaps();
		expect(hasOtherPlaces()).toBe(true);
	});
});
