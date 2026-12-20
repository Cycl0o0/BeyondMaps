import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { destination, distance, project } from "../../app/core/geodesy.ts";
import { type Moving, vehiclesAt } from "../../app/core/moving.ts";
import type { StopVisit } from "../../app/core/route.ts";
import type { Json } from "../../app/data/json.ts";
import { moving } from "../../app/data/transit.ts";

/** The vehicles of public transport, from bits of runs made up in the format of Transitous, around the centre of Sainte-Lune (VehiclesTest.kt, testdata/README.md). */
describe("the vehicles of public transport", () => {
	const area = { south: 46.112, west: -0.438, north: 46.132, east: -0.422 };
	const segments = moving(JSON.parse(readFileSync(new URL("../../../testdata/answers/transit_vehicles.json", import.meta.url), "utf8")) as Json, area);

	it("are the runs that pass here", () => {
		// Two coaches from far away go by it without stopping: left out.
		expect(segments).toHaveLength(49);
		expect(segments.every((s) => s.path.length >= 2 && s.arrival >= s.departure && s.tripId !== "")).toBe(true);
		expect(segments.some((s) => s.mode === "TRAM" && s.color !== null)).toBe(true);
		expect(segments.some((s) => s.mode === "COACH")).toBe(false);
	});

	it("are each once, on their way", () => {
		const t = segments.map((s) => s.departure).sort((a, b) => a - b)[Math.floor(segments.length / 2)]!;
		const now = vehiclesAt(segments, t);
		expect(new Set(now.map((v) => v.segment.tripId)).size).toBe(now.length);
		expect(now.length).toBeGreaterThan(0);
		for (const v of now) {
			const path = v.segment.path;
			const off = Math.min(...path.slice(1).map((p, i) => project(v.at, path[i]!, p)[1]));
			expect(off).toBeLessThan(5);
		}
	});

	it("go as far as their time between two stops, and wait at them", () => {
		const stop = (name: string, at: { lat: number; lon: number }, time: number): StopVisit => ({ name, position: at, stopId: null, time, scheduled: time, platform: null });
		const a = { lat: 46.118, lon: -0.43 };
		const b = destination(a, 0, 1_000);
		const c = destination(b, 90, 500);
		const t0 = Date.parse("2026-12-18T10:00:00Z");
		const first: Moving = { tripId: "run", line: "T1", mode: "TRAM", color: null, textColor: null, from: stop("A", a, t0), to: stop("B", b, t0 + 100_000), departure: t0, arrival: t0 + 100_000, realtime: true, path: [a, b] };
		const second: Moving = { ...first, from: stop("B", b, t0 + 130_000), to: stop("C", c, t0 + 180_000), departure: t0 + 130_000, arrival: t0 + 180_000, path: [b, c] };
		const run = [second, first];
		const half = vehiclesAt(run, t0 + 50_000)[0]!;
		expect(Math.abs(distance(a, half.at) - 500)).toBeLessThan(5);
		expect(Math.min(half.bearing, 360 - half.bearing)).toBeLessThan(1);
		const waiting = vehiclesAt(run, t0 + 115_000)[0]!;
		expect(waiting.stopped).toBe(true);
		expect(distance(b, waiting.at)).toBeLessThan(1);
		expect(Math.abs(vehiclesAt(run, t0 + 150_000)[0]!.bearing - 90)).toBeLessThan(1);
		expect(distance(a, vehiclesAt(run, t0 - 60_000)[0]!.at)).toBeLessThan(1);
		expect(vehiclesAt(run, t0 - 600_000)).toEqual([]);
		expect(vehiclesAt(run, t0 + 400_000)).toEqual([]);
	});
});
