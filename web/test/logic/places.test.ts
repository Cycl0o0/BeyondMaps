import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { destination, quick } from "../../app/core/geodesy.ts";
import { tileOf } from "../../app/core/grids.ts";
import { similarity } from "../../app/core/agreement.ts";
import { kindOf, type Place, type Service } from "../../app/core/place.ts";
import { type MapboxPlace, mapboxPlaces, placesInTile, SHOWN } from "../../app/core/surroundings.ts";
import { folded } from "../../app/core/text.ts";
import { drawable, mergePlaces, rank, shown, tilesOf, without } from "../../app/data/mapPlaces.ts";

/** The places of HERE's and TomTom's maps, from the tiles made up around the church of Sainte-Lune (MapPlacesTest.kt, testdata/README.md), each once. */
describe("the places of HERE and TomTom on the map, near the church", () => {
	const point = { lat: 46.11799, lon: -0.42984 };
	const places = (service: Service, name: string) => {
		const file = readFileSync(new URL(`../../../testdata/tiles/${name}.mvt`, import.meta.url));
		return placesInTile(service, file.buffer.slice(file.byteOffset, file.byteOffset + file.byteLength) as ArrayBuffer, tileOf(point, 17), "fr");
	};
	const here = places("Here", "here");
	const tomtom = places("TomTom", "tomtom");
	const merged = mergePlaces({ Here: here, TomTom: tomtom });

	it("are named places where the tiles have them", () => {
		expect(here.length).toBeGreaterThanOrEqual(10);
		expect(tomtom.length).toBeGreaterThanOrEqual(10);
		const all = [...here, ...tomtom];
		// A tile of zoom 17 is some 220 m wide here.
		expect(all.every((p) => quick(p.position, point) < 400 && SHOWN.has(p.kind) && p.name.trim() !== "")).toBe(true);
	});

	it("come once when both know them, those first", () => {
		expect(merged.some((f) => Object.keys(f.by).length === 2)).toBe(true);
		expect(merged.length).toBeLessThan(here.length + tomtom.length);
		for (const a of merged) for (const b of merged) if (a !== b && a.best.name === b.best.name) expect(quick(a.best.position, b.best.position), a.best.name).toBeGreaterThan(30);
		const both = merged.find((f) => Object.keys(f.by).length === 2)!;
		const one = merged.find((f) => Object.keys(f.by).length === 1 && f.best.kind === both.best.kind);
		if (one) expect(rank(both)).toBeGreaterThan(rank(one));
	});

	it("leave Mapbox what it draws, and room for its names", () => {
		const f = merged[0]!;
		expect(without([f], [[f.best.name, f.best.position]], 17)).toEqual([]);
		// Another name in its room: at zoom 17, 20 m away; up close, there is room for both.
		const beside = destination(f.best.position, 90, 20);
		expect(without([f], [["Tout autre chose", beside]], 17)).toEqual([]);
		expect(without([f], [["Tout autre chose", beside]], 20)).toEqual([f]);
		expect(without([f], [[f.best.name, destination(f.best.position, 0, 300)]], 17)).toEqual([f]);
	});

	it("are looked for only from a street's scale", () => {
		const street = tilesOf({ south: 46.1167, west: -0.4317, north: 46.1192, east: -0.4277 })!;
		expect(street.length).toBeGreaterThanOrEqual(1);
		expect(street.length).toBeLessThanOrEqual(4);
		expect(street.every((t) => t.z === 16)).toBe(true);
		expect(tilesOf({ south: 46.08, west: -0.5, north: 46.16, east: -0.35 })).toBeNull();
	});

	it("read the services' words as kinds", () => {
		expect(kindOf(["restaurant"])).toBe("Food");
		expect(kindOf(["clothes"])).toBe("Shop");
		expect(kindOf(["clothing_shop"])).toBe("Shop");
		expect(kindOf(["clinic"])).toBe("Health");
		for (const w of ["barber", "estate_agent", "bicycle_rental"]) expect(kindOf([w]), w).toBe("Place");
	});
});

/** The places the four services give around two streets of Sainte-Lune, one of shops and a quiet one: tiles made up in the format of each (MapPlacesTest.kt). */
describe("the places of the four services", () => {
	const bytes = (name: string): ArrayBuffer => {
		const file = readFileSync(new URL(`../../../testdata/tiles/${name}.mvt`, import.meta.url));
		return file.buffer.slice(file.byteOffset, file.byteOffset + file.byteLength) as ArrayBuffer;
	};
	const around = (name: string, point: { lat: number; lon: number }): Record<"Here" | "TomTom" | "Esri", Place[]> => {
		const read = (service: Service, file: string) => placesInTile(service, bytes(`${name}-${file}`), tileOf(point, 16), "fr");
		return { Here: read("Here", "here"), TomTom: read("TomTom", "tomtom"), Esri: read("Esri", "esri") };
	};
	const mapboxAround = (name: string, point: { lat: number; lon: number }): MapboxPlace[] => mapboxPlaces(bytes(`${name}-mapbox`), tileOf(point, 16), "fr");
	const shops = around("cometes", { lat: 46.12475, lon: -0.43167 });
	const quiet = around("noctiluques", { lat: 46.12855, lon: -0.43214 });
	const shopsMapbox = mapboxAround("cometes", { lat: 46.12475, lon: -0.43167 });
	const quietMapbox = mapboxAround("noctiluques", { lat: 46.12855, lon: -0.43214 });

	it("take Foursquare's places from Esri, with their kinds", () => {
		expect(shops.Esri.length).toBeGreaterThan(50);
		expect(shops.Esri.find((p) => p.name === "Au Croissant de Lune cours des Trois-Comètes")?.kind).toBe("Bakery");
		expect(shops.Esri.find((p) => p.name === "Pharmacie des Trois-Comètes")?.kind).toBe("Pharmacy");
		expect(shops.Esri.find((p) => p.name === "Le Nadir")?.kind).toBe("Food");
		// Stops are left to Mapbox's map, and a car rental is no sport.
		expect(quiet.Esri.filter((p) => p.name.startsWith("Orbite") || p.name.startsWith("Station Noctiluques"))).toEqual([]);
		expect(kindOf(["food_and_drinks_shop"])).toBe("Grocery");
		expect(kindOf(["transport hub"])).toBe("Place");
	});

	it("make one place of a shop three services know", () => {
		const merged = mergePlaces(shops);
		const bakery = merged.filter((f) => Object.values(f.by).some((p) => p?.name === "Au Croissant de Lune cours des Trois-Comètes"));
		expect(bakery).toHaveLength(1);
		expect(Object.keys(bakery[0]!.by).sort()).toEqual(["Esri", "Here", "TomTom"]);
		// TomTom lists the café twice, the second time as « L'Heure Bleue Café ».
		expect(merged.filter((f) => Object.values(f.by).some((p) => p?.name.startsWith("L'Heure Bleue")))).toHaveLength(1);
	});

	it("show a place Mapbox knows once, under its name", () => {
		// « Tacos comète » on Mapbox's map; « Tac'Oz Comète Vieux-Port » for HERE, « Tac'Oz Comète Sainte-Lune Vieux-Port » for TomTom.
		const merged = mergePlaces(shops);
		const snack = (f: { by: object }) => Object.values(f.by).some((p: Place | undefined) => p?.name.startsWith("Tac'Oz"));
		expect(merged.filter(snack)).toHaveLength(1);
		// « Résidence Séléné Sainte-Lune » on Mapbox's map; « Séléné » for HERE, « Sarl Séléné » for TomTom.
		const homes = mergePlaces(quiet);
		const ours: number[] = [];
		for (const zoom of [16.6, 17.2, 17.8, 18.4, 19, 19.8]) {
			const seen = shown(merged, shopsMapbox, zoom);
			expect(seen.filter((f) => f.best.name.startsWith("Tac'Oz")), `${zoom}`).toEqual([]);
			const it = seen.find(snack);
			if (it) {
				expect(it.best.name).toBe("Tacos comète");
				ours.push(zoom);
			}
			const near = shown(homes, quietMapbox, zoom);
			expect(near.filter((f) => folded(f.best.name).includes("selene") && f.best.name !== "Résidence Séléné Sainte-Lune"), `${zoom}`).toEqual([]);
		}
		// Mapbox leaves it out where the theatre's name takes its room: there it is ours to show, under Mapbox's name.
		expect(ours).toEqual([17.2]);
		// Up close Mapbox has room for it, and writes it itself.
		expect(shown(merged, shopsMapbox, 19.8).filter(snack)).toEqual([]);
		// What it does not know is shown where there is room: more up close.
		const far = shown(merged, shopsMapbox, 16.6).length;
		const close = shown(merged, shopsMapbox, 19).length;
		expect(far).toBeGreaterThan(0);
		expect(close).toBeGreaterThan(far);
		expect(close).toBeGreaterThanOrEqual(5);
		expect(close).toBeLessThan(merged.length);
	});

	it("keep the room of the names Mapbox writes", () => {
		const f = mergePlaces(shops).find((g) => g.best.name === "Maison Cassiopée")!;
		const near: MapboxPlace = { names: ["Tout autre chose"], position: destination(f.best.position, 90, 5), rank: 1, size: 16, group: "food_and_drink" };
		expect(shown([f], [near], 17)).toEqual([]);
		expect(shown([f], [{ ...near, position: destination(f.best.position, 90, 300) }], 17)).toHaveLength(1);
		// One it would not write at this zoom leaves the room: Standard writes a place to eat of rank 6 only from zoom 18.
		expect(shown([f], [{ ...near, rank: 6 }], 17)).toHaveLength(1);
		expect(shown([f], [{ ...near, rank: 6 }], 18)).toEqual([]);
		expect(drawable({ ...near, rank: 5 }, 17)).toBe(true);
		expect(drawable({ ...near, rank: 6 }, 17.9)).toBe(false);
	});

	it("find a name written otherwise", () => {
		expect(similarity("Tacos comète", "Tac'Oz Comète Vieux-Port")).toBe(1);
		expect(similarity("Résidence Séléné Sainte-Lune", "Séléné")).toBe(1);
		expect(similarity("Lunaburger Sainte-Lune Noctiluques", "Luna Burger")).toBe(1);
		expect(similarity("Les trois comètes", "Épicerie Les 3 Comètes")).toBe(1);
		expect(similarity("Luna Pizza", "Le four à pizza")).toBeLessThan(0.6);
		expect(similarity("Le Petit Zénith", "Le Noctambule")).toBeLessThan(0.6);
		expect(similarity("Tacos comète", "Tacos Food Market")).toBeLessThan(0.6);
	});
});
