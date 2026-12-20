import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { type Car, gramsOf, greener, hint, listGrams, slower } from "../../app/core/emissions.ts";
import { Format } from "../../app/core/format.ts";
import { destination, quick } from "../../app/core/geodesy.ts";
import type { LatLon } from "../../app/core/latlon.ts";
import { countOf, isStation, nearestRentals, stationName, stationOf } from "../../app/core/rentals.ts";
import type { Leg, Route, Span, TravelMode } from "../../app/core/route.ts";
import { rentals } from "../../app/data/transit.ts";

/**
 * The same answer as the app's tests (RentalsTest.kt), made up in the format of Transitous for the centre of Sainte-Lune
 * (testdata/README.md): the town's bikes (Vélune), scooters and bikes left in the street (Filante) or at their operator's
 * spots (sillage), and shared cars (Carrosse).
 */
const all = rentals(JSON.parse(readFileSync(new URL("../../../testdata/answers/transit_rentals.json", import.meta.url), "utf8")));
const of = (name: string) => all.filter((r) => r.operator.name === name);

describe("shared vehicles", () => {
	it("reads city bikes from their stations' counts", () => {
		const bikes = of("Vélune");
		expect(bikes).toHaveLength(10);
		expect(bikes.every((r) => r.docked && r.ride === "Bike")).toBe(true);
		expect(bikes.find((r) => r.station === "Place des Eclipses")!.fleet).toEqual([{ ride: "Bike", electric: true, count: 5 }]);
		expect(countOf(bikes.find((r) => r.station === "Port des Syzygies")!)).toBe(0);
	});

	it("takes a station of the map, or of a search, for the operator's station a few steps away, or a little further under its name", () => {
		const square = all.find((r) => r.station === "Place des Eclipses")!;
		expect(stationOf(all, destination(square.at, 90, 12), null)).toBe(square);
		const further = destination(square.at, 90, 60);
		expect(stationOf(all, further, "Vélune - Place des Éclipses")).toBe(square);
		expect(stationOf(all, further, null)).toBeNull();
		expect(stationOf(all, further, "Café du Quai")).toBeNull();
		expect(stationOf(all, { lat: 46.09, lon: -0.46 }, null)).toBeNull();
		for (const w of ["bicycle-share", "Vélos en libre-service", "Bicycle Sharing Location", "Location de vélos"]) expect(isStation(w), w).toBe(true);
		for (const w of [null, "Café", "bicycle", "Parking vélos"]) expect(isStation(w), String(w)).toBe(false);
	});

	it("reads an operator of the street from its vehicles, a few metres apart being one spot", () => {
		const street = of("Filante sainte-lune");
		expect(street.every((r) => r.station === null && !r.docked)).toBe(true);
		// One that is reserved and one out of order are not for hire.
		expect(street.reduce((n, r) => n + countOf(r), 0)).toBe(43);
		expect(street).toHaveLength(14);
		expect(street.every((a) => street.every((b) => a === b || quick(a.at, b.at) >= 25))).toBe(true);
		expect(street.every((r) => r.link?.startsWith("https://go.filante.example.org/vehicles/"))).toBe(true);
	});

	it("shows an operator's spots with their vehicles, never their codes", () => {
		const spots = of("sillage");
		expect(spots.reduce((n, r) => n + countOf(r), 0)).toBe(19);
		expect(countOf(spots.find((r) => r.station === "Éclipses")!)).toBe(5);
		expect(spots.some((r) => r.station?.includes("_"))).toBe(false);
	});

	it("counts shared cars by those listed at a station, not by its figure", () => {
		const cars = of("Carrosse Haute-Rive");
		expect(new Set(cars.map((r) => r.station))).toEqual(new Set(["Équinoxes", "Zénith"]));
		expect(cars.every((r) => r.ride === "Car" && countOf(r) === 2)).toBe(true);
	});

	it("offers the nearest of each sort once", () => {
		const here = { lat: 46.11853, lon: -0.42932 };
		const near = nearestRentals(all, here);
		expect(new Set(near.map((r) => r.id)).size).toBe(near.length);
		expect(near.length).toBeLessThanOrEqual(6);
		expect(near.some((r) => countOf(r) === 0)).toBe(false);
		expect([...near].sort((a, b) => quick(a.at, here) - quick(b.at, here))).toEqual(near);
	});

	it("drops the names that are codes", () => {
		expect(stationName("saintelune_parking_Arceau_20417_zidSIL01K4Q")).toBeNull();
		expect(stationName("4512")).toBeNull();
		expect(stationName("12 Rue de la Lune-Rousse (2)")).toBe("12 Rue de la Lune-Rousse");
		expect(stationName("Zénith (Capitainerie)")).toBe("Zénith (Capitainerie)");
	});
});

// ----- what a way emits (EmissionsTest.kt) -----

const now = Date.parse("2026-12-18T08:00:00Z");
const line = (km: number, points = 11): LatLon[] => Array.from({ length: points }, (_, i) => ({ lat: 46 + ((km / 111.195) * i) / (points - 1), lon: -0.5 }));
const leg = (mode: string, km: number, from: number, minutes: number): Leg =>
	({ mode, line: "1", headsign: null, agency: null, from: { name: "A", position: { lat: 46, lon: -0.5 }, stopId: null, time: null, scheduled: null }, to: { name: "A", position: { lat: 46, lon: -0.5 }, stopId: null, time: null, scheduled: null }, departure: from, arrival: from + minutes * 60_000, scheduledDeparture: null, realtime: false, cancelled: false, stops: [], distanceM: km * 1000, color: null, textColor: null, geometry: line(km), tripId: null, told: [] }) as unknown as Leg;
const route = (mode: TravelMode, km: number, minutes: number, limits: Span<number>[] = [], legs: Leg[] = []): Route =>
	({ mode, router: "Valhalla", distanceM: km * 1000, durationS: minutes * 60, summary: "", geometry: line(km), steps: [], legs, limits, congestion: [], incidents: [], notices: [], arrival: legs.at(-1)?.arrival ?? null }) as unknown as Route;
const car: Car = "Combustion";

describe("what a way emits", () => {
	it("counts a car with its driver, and a bike as nothing", () => {
		expect(gramsOf(route("Drive", 100, 60), car)).toBeCloseTo(17_689.4, 0);
		expect(gramsOf(route("Drive", 100, 60), "Electric")).toBeCloseTo(1_934.3, 0);
		expect(gramsOf(route("Cycle", 12, 40), car)).toBe(0);
	});

	it("counts public transport leg by leg, and not a ferry", () => {
		const trip = route("Transit", 7, 30, [], [leg("WALK", 0.5, now, 6), leg("TRAM", 5, now + 400_000, 15), leg("BUS", 1.5, now + 1_400_000, 6)]);
		expect(gramsOf(trip, car)).toBeCloseTo(5 * 3.8 + 1.5 * 113.5, 2);
		expect(gramsOf(route("Transit", 3, 20, [], [leg("FERRY", 3, now, 20)]), car)).toBeNull();
	});

	it("tells what 110 rather than 130 changes", () => {
		const s = slower(route("Drive", 40, 30, [{ from: 0, to: 5, value: 130 }, { from: 5, to: 10, value: 90 }]), car)!;
		expect(s.meters).toBeCloseTo(20_000, -2);
		expect(s.seconds).toBeCloseTo(20_000 / (110 / 3.6) - 20_000 / (130 / 3.6), 0);
		expect(s.grams).toBeCloseTo(20 * 176.894 * 0.2, 0);
		expect(slower(route("Drive", 40, 30, [{ from: 0, to: 1, value: 130 }]), car)).toBeNull();
	});

	it("offers a greener way only when it is reasonable", () => {
		expect(greener(route("Drive", 3, 8), [route("Walk", 2.8, 36), route("Cycle", 3, 11)], car, null)!.route.mode).toBe("Cycle");
		const tram = route("Transit", 10, 18, [], [leg("TRAM", 10, now + 420_000, 18)]);
		expect(greener(route("Drive", 10, 15), [route("Cycle", 10, 35), tram], car, now)!.route.mode).toBe("Transit");
		expect(greener(route("Drive", 10, 15), [route("Transit", 10, 18, [], [leg("BUS", 10, now + 420_000, 18)])], "Electric", now)).toBeNull();
	});

	it("chooses the message of a drive", () => {
		expect(hint(route("Drive", 3, 8), null, car, null)).toBe("Short");
		expect(hint(route("Drive", 60, 35, [{ from: 0, to: 10, value: 130 }]), null, car, null)).toBe("Slower");
		expect(hint(route("Drive", 12, 20), route("Transit", 12, 28, [], [leg("TRAM", 12, now, 28)]), car, null)).toBe("Transit");
		expect(hint(route("Drive", 12, 20), route("Transit", 12, 75, [], [leg("BUS", 12, now, 75)]), car, null)).toBe("Share");
	});

	it("marks the lowest of a list only when it is clearly lower", () => {
		expect(listGrams([route("Drive", 2.4, 7), route("Drive", 2.7, 7)], car).least).toBe(0);
		expect(listGrams([route("Drive", 35, 35), route("Drive", 37, 39)], car).least).toBe(-1);
	});

	it("writes grams as the app does", () => {
		const f = new Format("Metric", "fr-FR");
		expect([0.2, 7.6, 345, 1_449, 12_345, 1.2e6].map((g) => String(f.carbon(g)).replace(/\u00a0/g, " "))).toEqual(["0 g", "8 g", "350 g", "1,4 kg", "12 kg", "1,2 t"]);
	});
});
