import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { levelsOf, parseIndoor, sortedLevels } from "../../app/core/indoor.ts";

/** The plan inside the station of Sainte-Lune, a made-up one, as Overpass would answer with it (IndoorTest.kt, testdata/README.md). */
describe("the plans inside buildings", () => {
	const plan = parseIndoor(JSON.parse(readFileSync(new URL("../../../testdata/answers/overpass_indoor.json", import.meta.url), "utf8")));

	it("read the floors as they are written", () => {
		expect(levelsOf("0;1")).toEqual(["0", "1"]);
		expect(levelsOf("-1;0;2")).toEqual(["-1", "0", "2"]);
		expect(levelsOf("0-2")).toEqual(["0", "1", "2"]);
		expect(levelsOf("0.0")).toEqual(["0"]);
		expect(levelsOf("1.5")).toEqual(["1.5"]);
		expect(sortedLevels(["2", "Mezzanine", "-1", "0", "1", "0"])).toEqual(["-1", "0", "1", "2", "Mezzanine"]);
	});

	it("give the station's rooms, corridors and doors on each floor", () => {
		expect(plan.levels).toEqual(["-1", "0", "1", "2"]);
		const rooms = plan.shapes.filter((s) => s.kind === "Room");
		expect(rooms.length).toBeGreaterThanOrEqual(70);
		expect(plan.shapes.filter((s) => s.kind === "Corridor").length).toBeGreaterThanOrEqual(20);
		expect(plan.shapes.filter((s) => s.kind === "Door").length).toBeGreaterThanOrEqual(30);
		expect(plan.shapes.some((s) => s.name === "Hall Nord")).toBe(true);
		for (const level of ["-1", "0"]) expect(plan.shapes.filter((s) => s.levels.includes(level)).length, level).toBeGreaterThan(20);
	});
});
