import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { length, quick } from "../../app/core/geodesy.ts";
import type { LatLon } from "../../app/core/latlon.ts";
import { isWalk, type Route, type TravelMode, transitKind } from "../../app/core/route.ts";
import { mergeRoutes, parseEsri, parseHereTransit, parseTomTom, type RouteRequest } from "../../app/data/directions.ts";
import type { Json } from "../../app/data/json.ts";
import type { TransitWords } from "../../app/data/transit.ts";

/** Every service's routes, from answers made up in the format of each: from the quay of Sainte-Lune to its street of shops (RoutesTest.kt, testdata/README.md). */
const json = (name: string): Json => JSON.parse(readFileSync(new URL(`../../../testdata/answers/${name}.json`, import.meta.url), "utf8"));
const words: TransitWords = { walkTo: (p) => `Walk to ${p}`, take: (l, t, f) => `Take ${l} towards ${t} at ${f}`, arriveAt: (p) => `Arrive at ${p}`, start: "start", destination: "destination" };
const request = (mode: TravelMode, line: LatLon[]): RouteRequest => ({ stops: [line[0]!, line.at(-1)!], mode, avoid: [], timing: { when: "now" }, alternatives: true, language: "fr", imperial: false });
const shifted = (line: LatLon[], dLat: number) => line.map((p) => ({ lat: p.lat + dLat, lon: p.lon }));

describe("the routes of every service", () => {
	it("come from TomTom by car, on foot and by bike", () => {
		for (const [name, mode] of [["tomtom_drive", "Drive"], ["tomtom_walk", "Walk"], ["tomtom_cycle", "Cycle"]] as const) {
			const routes = parseTomTom(json(name), mode);
			expect(routes.length, name).toBeGreaterThanOrEqual(1);
			expect(routes.length, name).toBeLessThanOrEqual(3);
			const r = routes[0]!;
			expect(r.router).toBe("TomTom");
			expect(Math.abs(r.distanceM - length(r.geometry)), name).toBeLessThan(r.distanceM * 0.05);
			expect(r.steps[0]!.maneuver.type).toBe("depart");
			expect(r.steps.at(-1)!.maneuver.type).toBe("arrive");
			expect(Math.abs(r.distanceM - r.steps.reduce((a, s) => a + s.distanceM, 0)), name).toBeLessThan(5);
			expect(r.steps.every((s) => s.instruction.trim() !== "")).toBe(true);
		}
		const drive = parseTomTom(json("tomtom_drive"), "Drive")[0]!;
		expect(drive.typicalS).not.toBeNull();
		expect(drive.summary).not.toBe("");
	});

	it("come from Esri on foot and by car", () => {
		const walk = parseEsri(json("esri_walk"), "Walk")[0]!;
		expect(walk.router).toBe("Esri");
		expect(Math.abs(walk.durationS - 21 * 60)).toBeLessThan(60);
		expect(Math.abs(walk.distanceM - 1_734)).toBeLessThan(5);
		expect(Math.abs(walk.distanceM - length(walk.geometry))).toBeLessThan(walk.distanceM * 0.05);
		expect(walk.steps[0]!.maneuver.type).toBe("depart");
		expect(walk.steps.at(-1)!.maneuver.type).toBe("arrive");
		// Each direction where the length of those before it ends: the last one at the end of the line.
		expect(quick(walk.steps.at(-1)!.at, walk.geometry.at(-1)!)).toBeLessThan(40);
		expect(walk.steps.some((s) => s.instruction.includes("Location"))).toBe(false);
		const drive = parseEsri(json("esri_drive"), "Drive")[0]!;
		expect(drive.durationS).toBeGreaterThan(240);
		expect(drive.durationS).toBeLessThan(1_200);
		expect(drive.steps.length).toBeGreaterThanOrEqual(4);
	});

	it("come from HERE by public transport", () => {
		const routes = parseHereTransit(json("here_transit"), words);
		expect(routes.length).toBeGreaterThanOrEqual(2);
		for (const r of routes) {
			expect(r.router).toBe("Here");
			expect(r.mode).toBe("Transit");
			expect(r.legs[0]!.from.name).toBe("start");
			expect(r.legs.at(-1)!.to.name).toBe("destination");
			expect(r.arrival!).toBeGreaterThan(r.departure!);
			expect(r.steps).toHaveLength(r.legs.length + 1);
		}
		const tram = routes[0]!.legs.find((l) => !isWalk(l))!;
		expect(tram.line).toBe("T1");
		expect(tram.mode).toBe("TRAM");
		expect(transitKind(tram.mode)).toBe("Tram");
		expect(tram.color).not.toBeNull();
		expect(tram.stops.length).toBeGreaterThan(0);
		expect(tram.geometry.length).toBeGreaterThan(2);
	});

	it("give the same way once, with what each service says of it", () => {
		const tomtom = parseTomTom(json("tomtom_drive"), "Drive");
		const first = tomtom[0]!;
		const asked = request("Drive", first.geometry);
		const alone = mergeRoutes([[{ router: "TomTom" }, tomtom]], asked).length;
		// The same way as another service draws it, some ten meters aside, a minute longer.
		const aside: Route = { ...first, router: "Esri", durationS: first.durationS + 60, geometry: shifted(first.geometry, 0.00008) };
		const merged = mergeRoutes([[{ router: "Esri" }, [aside]], [{ router: "TomTom" }, tomtom]], asked);
		expect(merged).toHaveLength(alone);
		const way = merged.find((r) => r.geometry === first.geometry)!;
		expect(way.said!.map((e) => e.router)).toEqual(["TomTom", "Esri"]);
		expect(way.said!.at(-1)!.durationS).toBeCloseTo(first.durationS + 60);
		// A way elsewhere is another.
		const elsewhere: Route = { ...first, router: "Esri", geometry: shifted(first.geometry, 0.01) };
		expect(mergeRoutes([[{ router: "TomTom" }, tomtom], [{ router: "Esri" }, [elsewhere]]], asked)).toHaveLength(alone + 1);
	});

	it("give the quiet way by bike after the others, or as one of them", () => {
		const bike = parseTomTom(json("tomtom_cycle"), "Cycle");
		const asked = request("Cycle", bike[0]!.geometry);
		const same: Route = { ...bike[0]!, router: "Valhalla", quiet: true };
		expect(mergeRoutes([[{ router: "TomTom" }, bike], [{ router: "Valhalla", quiet: true }, [same]]], asked).find((r) => r.geometry === bike[0]!.geometry)?.quiet).toBe(true);
		const elsewhere: Route = { ...bike[0]!, router: "Valhalla", quiet: true, distanceM: bike[0]!.distanceM * 1.1, geometry: shifted(bike[0]!.geometry, 0.01) };
		const merged = mergeRoutes([[{ router: "TomTom" }, bike], [{ router: "Valhalla", quiet: true }, [elsewhere]]], asked);
		expect(merged.filter((r) => r.quiet)).toHaveLength(1);
		expect(merged.at(-1)!.quiet).toBe(true);
	});

	it("give the same trip by public transport once", () => {
		const here = parseHereTransit(json("here_transit"), words);
		const trip = here[0]!;
		const asked = request("Transit", trip.geometry);
		const transitous: Route = { ...trip, router: "Transitous", departure: trip.departure! + 60_000, arrival: trip.arrival! + 60_000 };
		const merged = mergeRoutes([[{ router: "Here" }, here], [{ router: "Transitous" }, [transitous]]], asked);
		expect(merged.find((r) => r.router === "Transitous")!.said!.map((e) => e.router)).toEqual(["Transitous", "Here"]);
		expect(merged).toHaveLength(here.length);
	});
});
