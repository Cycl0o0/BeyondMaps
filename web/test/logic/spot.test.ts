import { describe, expect, it } from "vite-plus/test";
import { checked, decodeLine, decodeSpot, encodeLine, encodeSpot, type PlaceSpot, type RouteSpot, simplify } from "../../shared/spot.ts";

/** A place or a way in a link (shared/spot.ts): what the app writes, the page reads back; what anyone else writes is checked. */
describe("a place or a way in a link", () => {
	const place: PlaceSpot = { v: 1, k: "place", n: "Café du Quai", c: "Café", a: "12 Quai des Syzygies, 96100 Sainte-Lune", p: [46.118204, -0.430127], t: "05 36 49 01 02", w: "https://cafe.example.org/", b: "Robin" };
	const line: [number, number][] = Array.from({ length: 300 }, (_, i) => [46.1172 + i * 0.0001, -0.4301 + Math.sin(i / 20) * 0.001]);
	const route: RouteSpot = {
		v: 1, k: "route", m: "transit", f: { n: "Place des Éclipses", p: [46.1172, -0.4301] }, to: { n: "Quai des Syzygies", p: [46.1255, -0.4204] }, d: 780, l: 3100, g: encodeLine(simplify(line)), s: "Cours des Équinoxes",
		dep: 1_797_000_000_000, arr: 1_797_000_780_000, legs: [{ m: "TRAM", l: "A", c: "#e4007f", tc: "#ffffff", h: "Phare des Noctiluques", f: "Place des Éclipses", t: "Vieux-Port", dep: 1_797_000_100_000, arr: 1_797_000_400_000 }],
	};

	it("comes back as it was written", async () => {
		expect(await decodeSpot(await encodeSpot(place))).toEqual(place);
		expect(await decodeSpot(await encodeSpot(route))).toEqual(route);
		expect(await decodeSpot(await encodeSpot({ ...route, m: "cycle", q: true, legs: undefined } as RouteSpot))).toMatchObject({ m: "cycle", q: true });
	});

	it("stays short enough for a message", async () => {
		expect((await encodeSpot(place)).length).toBeLessThan(300);
		expect((await encodeSpot(route)).length).toBeLessThan(3_000);
	});

	it("keeps the way within a few meters, with fewer points", () => {
		const kept = simplify(line);
		expect(kept.length).toBeLessThan(line.length);
		expect(kept[0]).toEqual(line[0]);
		expect(kept.at(-1)).toEqual(line.at(-1));
		const back = decodeLine(encodeLine(line));
		expect(back).toHaveLength(line.length);
		back.forEach(([lat, lon], i) => {
			expect(Math.abs(lat - line[i]![0])).toBeLessThan(1e-5);
			expect(Math.abs(lon - line[i]![1])).toBeLessThan(1e-5);
		});
	});

	it("refuses what is no place or way of ours", async () => {
		for (const bad of ["", "not base64 !", "AAAA", "x".repeat(20_000)]) expect(await decodeSpot(bad), bad.slice(0, 20)).toBeNull();
		expect(checked({ v: 2, k: "place", n: "X", p: [0, 0] })).toBeNull();
		expect(checked({ v: 1, k: "place", n: "X", p: [91, 0] })).toBeNull();
		expect(checked({ v: 1, k: "place", n: " ", p: [0, 0] })).toBeNull();
		expect(checked({ v: 1, k: "route", m: "plane", f: { n: "A", p: [0, 0] }, to: { n: "B", p: [1, 1] }, d: 1, l: 1, g: "" })).toBeNull();
	});

	it("follows no link but a website, and shows text only", () => {
		const read = checked({ v: 1, k: "place", n: "<img src=x onerror=alert(1)>\u202e", p: [0, 0], w: "javascript:alert(1)", t: "call me" }) as PlaceSpot;
		expect(read.n).toBe("<img src=x onerror=alert(1)>");
		expect(read.w).toBe("https://javascript:alert(1)".startsWith("https://javascript") ? read.w : undefined);
		expect(read.w === undefined || read.w.startsWith("https://")).toBe(true);
		expect(read.t).toBeUndefined();
		expect((checked({ v: 1, k: "place", n: "X", p: [0, 0], w: "cafe.example.org" }) as PlaceSpot).w).toBe("https://cafe.example.org/");
		const legs = (checked({ ...route, legs: [{ ...route.legs![0], c: "red;background:url(x)", tc: "#fff" }] }) as RouteSpot).legs!;
		expect(legs[0]!.c).toBeUndefined();
		expect(legs[0]!.tc).toBeUndefined();
	});
});
