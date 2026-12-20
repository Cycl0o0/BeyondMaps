// The tests of the app's core (CoreTest.kt, PointTest.kt), on its port.
import { describe, expect, it } from "vite-plus/test";
import { readFileSync } from "node:fs";
import { best, factsOf, merge, same, vote } from "../../app/core/agreement.ts";
import { duration, Format } from "../../app/core/format.ts";
import { bearing, boundsAround, destination, distance, quick } from "../../app/core/geodesy.ts";
import { fromPlusCode, lambert93, mercatorMeters, metersPerPixel, plusCode, sun, tileOf, tilePath, unworld, utm, world, written } from "../../app/core/grids.ts";
import { ALWAYS, DAY, type DayTime, type OpeningHours, ranges, status } from "../../app/core/hours.ts";
import { dms, inside, latLon, lonLat, parseLatLon } from "../../app/core/latlon.ts";
import { findLink, type LinkTarget, parseLink, writeLink } from "../../app/core/links.ts";
import { orElse, type Place, SERVICES, type Service } from "../../app/core/place.ts";
import { decode, decodeFlexible } from "../../app/core/polyline.ts";
import { isHere, mergeNearby, readTile, spelled, usable } from "../../app/core/surroundings.ts";
import { calm, folded } from "../../app/core/text.ts";
import { heightOf, metersOf, parseTilequery, type PointInfo } from "../../app/data/ground.ts";

const town = { lat: 46.118, lon: -0.4298 };

describe("positions", () => {
	it("are read and written", () => {
		for (const text of ["46.1180,-0.4298", " 46.1180N 0.4298W ", "46.1180, -0.4298"]) expect(parseLatLon(text)).toEqual(town);
		for (const bad of ["95,0", "46.1", "a,b", "-46S,1", "12 rue de la Paix", ""]) expect(parseLatLon(bad), bad).toBeNull();
		expect(dms(town)).toBe(`46°07'04.8"N 0°25'47.3"W`);
		expect(latLon(town)).toBe("46.118000,-0.429800");
		expect(lonLat(town)).toBe("-0.429800,46.118000");
	});

	it("are as far apart as GeographicLib says", () => {
		const paris = { lat: 48.853, lon: 2.3499 };
		expect(Math.abs(distance(paris, town) - 369_200)).toBeLessThan(1_500);
		expect(distance(paris, paris)).toBe(0);
		const far = destination(town, 60, 5_000);
		expect(Math.abs(distance(town, far) - 5_000)).toBeLessThan(15);
		expect(Math.abs(bearing(town, far) - 60)).toBeLessThan(0.2);
		expect(Math.abs(quick(town, far) - 5_000)).toBeLessThan(15);
		const around = boundsAround(town, 1_000);
		for (let b = 0; b < 360; b += 15) expect(inside(around, destination(town, b, 999))).toBe(true);
	});

	it("have their place on every grid", () => {
		const point = { lat: 46.11799, lon: -0.42984 };
		const [e, n] = mercatorMeters(point);
		expect(Math.abs(e + 47_849.6)).toBeLessThan(0.1);
		expect(Math.abs(n - 5_799_277.4)).toBeLessThan(0.1);
		expect(tilePath(tileOf(point, 16))).toBe("16/32689/23284");
		expect(metersPerPixel(point.lat, 16)).toBeCloseTo(1.66, 1);
		expect(quick(point, unworld(...world(point)))).toBeLessThan(0.001);
		const eiffel = utm({ lat: 48.8582, lon: 2.2945 })!;
		expect(eiffel.zone).toBe("31U");
		expect(Math.abs(eiffel.east - 448_251.9)).toBeLessThan(1);
		expect(Math.abs(eiffel.north - 5_411_932.7)).toBeLessThan(1);
		expect(utm(point)!.zone).toBe("30T");
		const sydney = utm({ lat: -33.8568, lon: 151.2153 })!;
		expect(sydney.zone === "56H" && Math.abs(sydney.north - 6_252_000) < 1_500).toBe(true);
		expect(utm({ lat: -85, lon: 0 })).toBeNull();
		const origin = lambert93({ lat: 46.5, lon: 3 })!;
		expect(Math.abs(origin.east - 700_000)).toBeLessThan(0.01);
		expect(Math.abs(origin.north - 6_600_000)).toBeLessThan(0.05);
		expect(lambert93({ lat: 52.5, lon: 13.4 })).toBeNull();
		expect(written(origin)).toBe("700\u202f000\u00a0E  6\u202f600\u202f000\u00a0N");
		expect(plusCode({ lat: 47.36559, lon: 8.524997 })).toBe("8FVC9G8F+6X");
		expect(plusCode({ lat: 20.3700625, lon: 2.7821875 })).toBe("7FG49QCJ+2V");
		expect(plusCode({ lat: -41.2730625, lon: 174.7859375 })).toBe("4VCPPQGP+Q9");
		expect(quick(fromPlusCode("8FVC9G8F+6X")!, { lat: 47.36559, lon: 8.524997 })).toBeLessThan(15);
		expect(fromPlusCode("9G8F+6X")).toBeNull();
	});

	it("see the sun rise and set", () => {
		const day = sun(new Date(2026, 11, 17, 12), { lat: 46.11799, lon: -0.42984 });
		const minutes = (t: number | null) => new Date(t!).getUTCHours() * 60 + new Date(t!).getUTCMinutes() + 60;
		expect(Math.abs(minutes(day.rise) - (8 * 60 + 39))).toBeLessThanOrEqual(3);
		expect(Math.abs(minutes(day.set) - (17 * 60 + 17))).toBeLessThanOrEqual(3);
		expect(sun(new Date(2026, 5, 21, 12), { lat: 70, lon: 25 }).alwaysUp).toBe(true);
		expect(sun(new Date(2026, 11, 21, 12), { lat: 70, lon: 25 })).toEqual({ rise: null, set: null, alwaysUp: false });
	});
});

describe("lines", () => {
	it("come in HERE's encoding", () => {
		const expected = [[50.10228, 8.69821], [50.10201, 8.69567], [50.10063, 8.6915], [50.09878, 8.68752]];
		for (const text of ["BFoz5xJ67i1B1B7PzIhaxL7Y", "BlBoz5xJ67i1BU1B7PUzIhaUxL7YU"]) {
			const points = decodeFlexible(text);
			expect(points.length).toBe(4);
			points.forEach((p, i) => expect(Math.abs(p.lat - expected[i]![0]!) < 1e-5 && Math.abs(p.lon - expected[i]![1]!) < 1e-5).toBe(true));
		}
		for (const bad of ["", "CFoz5xJ67i1B", "BFoz5xJ*", "BFoz5xJ", "BF_____________"]) expect(() => decodeFlexible(bad), bad).toThrow();
		expect(decodeFlexible("BF")).toEqual([]);
	});

	it("come in Google's", () => {
		expect(decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)).toEqual([{ lat: 38.5, lon: -120.2 }, { lat: 40.7, lon: -120.95 }, { lat: 43.252, lon: -126.453 }]);
		expect(decode("_p~iF~ps|U_ulL", 5).length).toBe(1);
	});
});

describe("words and values", () => {
	it("calm the signs written in capitals", () => {
		const signs: Record<string, string> = { "SAINTE-LUNE ECLIPSES": "Sainte-Lune Eclipses", "ECLIPSES St Elme - QUAI": "Eclipses St Elme - QUAI", "GARE SNCF": "Gare SNCF", "CHU SOLSTICE": "CHU Solstice", "ST ELME CAPITAINERIE": "St Elme Capitainerie", "GARE DE LA VILLE": "Gare de la Ville" };
		for (const [sign, said] of Object.entries(signs)) expect(calm(sign)).toBe(said);
		for (const same of ["Gare de Sainte-Lune", "ZI", "Les Pyrénées", "TGV", "McGuffin's"]) expect(calm(same)).toBe(same);
		expect(folded("Café de l'Hôtel")).toBe("cafe de l hotel");
	});

	it("are written as in the app", () => {
		const fr = new Format("Metric", "fr-FR");
		expect(String(fr.distance(852))).toBe("850\u00a0m");
		expect(String(fr.distance(1_230))).toBe("1,2\u00a0km");
		expect(String(fr.distance(996))).toBe("1,0\u00a0km");
		expect(String(fr.distance(12_300))).toBe("12\u00a0km");
		expect(String(fr.approach(338))).toBe("350\u00a0m");
		expect(String(fr.approach(83))).toBe("80\u00a0m");
		expect(String(new Format("Imperial", "en-US").distance(5_500))).toBe("3.4\u00a0mi");
		expect(duration(12)).toBe("1\u00a0min");
		expect(duration(3_900)).toBe("1\u00a0h\u00a005");
		expect(duration(3_560)).toBe("59\u00a0min");
		expect(duration(2 * 86_400 + 3 * 3_600, true)).toBe("2\u00a0j\u00a03\u00a0h");
	});
});

describe("opening hours", () => {
	const t = (day: number, h: number, m = 0): DayTime => ({ day, minute: h * 60 + m });
	// 14 December 2026 is a Monday (day 1).
	const at = (day: number, hour: number, minute = 0) => new Date(2026, 11, 13 + day, hour, minute);
	const hours: OpeningHours = {
		periods: [
			{ open: t(1, 12), close: t(1, 14, 30) }, { open: t(1, 19), close: t(1, 22, 30) },
			{ open: t(5, 12), close: t(6, 2) },
			{ open: t(6, 22), close: { day: 6, minute: DAY } }, { open: t(7, 0), close: t(7, 3) },
		],
	};

	it("say what is open, until when, and when next", () => {
		expect(status(hours, at(1, 13))).toEqual({ state: "open", at: t(1, 14, 30), minutesLeft: 90 });
		expect(status(hours, at(1, 15))).toEqual({ state: "closed", at: t(1, 19), inDays: 0 });
		expect(status(hours, at(1, 23))).toEqual({ state: "closed", at: t(5, 12), inDays: 4 });
		// Past midnight, the evening before still holds.
		expect(status(hours, at(6, 1))).toEqual({ state: "open", at: t(6, 2), minutesLeft: 60 });
		// Two periods that touch at midnight are one opening.
		expect(status(hours, at(6, 23))).toEqual({ state: "open", at: t(7, 3), minutesLeft: 240 });
		expect(status(hours, at(7, 12))).toEqual({ state: "closed", at: t(1, 12), inDays: 1 });
		expect(status(ALWAYS, at(3, 4))).toEqual({ state: "always" });
		expect(status({ periods: [1, 2, 3, 4, 5, 6, 7].map((d) => ({ open: { day: d, minute: 0 }, close: { day: (d % 7) + 1, minute: 0 } })) }, at(3, 4))).toEqual({ state: "always" });
		expect(ranges(hours, 1)).toEqual(["12:00–14:30", "19:00–22:30"]);
	});
});

describe("map links", () => {
	const tidy = (t: LinkTarget | null) => t && Object.fromEntries(Object.entries(t).filter(([, v]) => v !== null && v !== false && v !== undefined));
	const target = (text: string) => tidy(parseLink(text));

	it("are read, whoever wrote them", () => {
		expect(target("geo:46.1180,-0.4298")).toEqual({ position: town });
		expect(target("geo:46.1180,-0.4298,12;u=35?z=17")?.zoom).toBe(17);
		expect(target("geo:0,0?q=46.1185,-0.4290(Place%20des%20%C3%89clipses)")).toEqual({ position: { lat: 46.1185, lon: -0.429 }, query: "Place des Éclipses" });
		expect(target("geo:0,0?q=Halle+aux+Com%C3%A8tes,+Sainte-Lune")).toEqual({ query: "Halle aux Comètes, Sainte-Lune" });
		expect(target("geo:95,0")).toBeNull();
		expect(target("geo:")).toBeNull();
		expect(target("https://www.google.com/maps/@46.1180,-0.4298,15z")).toEqual({ position: town, zoom: 15 });
		const place = target("https://www.google.com/maps/place/Place+des+%C3%89clipses,+96100+Sainte-Lune/@46.1181,-0.4300,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d46.1179912!4d-0.4298388!16s");
		expect(place?.position).toEqual({ lat: 46.1179912, lon: -0.4298388 });
		expect(place?.query).toBe("Place des Éclipses, 96100 Sainte-Lune");
		expect(target("https://maps.google.com/?q=46.1180,-0.4298")?.position).toEqual(town);
		expect(target("https://www.google.com/maps/search/?api=1&query=Halle%20aux%20Com%C3%A8tes")?.query).toBe("Halle aux Comètes");
		expect(target("https://www.google.com/maps/dir/?api=1&origin=Sainte-Lune&destination=46.12,-0.43&travelmode=transit")).toEqual({ position: { lat: 46.12, lon: -0.43 }, directions: true, mode: "Transit", from: "Sainte-Lune" });
		expect(target("https://www.google.fr/maps/dir/Halle+aux+Com%C3%A8tes/Place+des+%C3%89clipses/@46.12,-0.43,15z/data=!3m1")).toEqual({ directions: true, from: "Halle aux Comètes", query: "Place des Éclipses" });
		expect(target("google.navigation:q=46.12,-0.43&mode=w")).toEqual({ position: { lat: 46.12, lon: -0.43 }, directions: true, mode: "Walk" });
		expect(target("https://maps.apple.com/?ll=46.1180,-0.4298&q=Sainte-Lune&z=14")).toEqual({ position: town, zoom: 14, query: "Sainte-Lune" });
		expect(target("https://maps.apple.com/?address=Place%20des%20%C3%89clipses,%20Sainte-Lune")?.query).toBe("Place des Éclipses, Sainte-Lune");
		expect(target("https://www.openstreetmap.org/#map=16/46.1180/-0.4298")).toEqual({ position: town, zoom: 16 });
		expect(target("https://www.openstreetmap.org/?mlat=46.12&mlon=-0.43#map=12/46.1/-0.4")).toEqual({ position: { lat: 46.12, lon: -0.43 }, zoom: 12 });
		expect(target("https://example.com/?q=46.12,-0.43")).toBeNull();
		expect(target("not a link")).toBeNull();
		for (const style of ["Google", "Apple", "OpenStreetMap", "Geo"] as const) expect(target(writeLink(style, { lat: 46.1180123, lon: -0.4298 }, "Café du Quai"))?.position, style).toEqual({ lat: 46.118012, lon: -0.4298 });
		expect(findLink("Place des Éclipses\nhttps://maps.app.goo.gl/x1")).toBe("https://maps.app.goo.gl/x1");
	});
});

describe("agreement", () => {
	const p = (name: string, kind: Place["kind"], lat = 46.118, phone: string | null = null): Place => ({ name, position: { lat, lon: -0.43 }, kind, service: "Here", address: {}, phone });

	it("recognises one place under several names", () => {
		expect(same(p("E.SOLSTICE Relais Sainte-Lune", "Fuel"), p("Solstice", "Fuel"))).toBe(true);
		expect(same(p("Café de l'Hôtel", "Cafe"), p("cafe hotel", "Food"))).toBe(true);
		expect(same(p("Chez Zoé", "Food", 46.118, "+33 5 36 49 01 42"), p("Le Bistrot", "Food", 46.118, "0536490142"))).toBe(true);
		expect(same(p("Gare de Sainte-Lune", "Rail"), p("Parking Gare de Sainte Lune", "Parking"))).toBe(false);
		expect(same(p("Croq'Lune", "Food"), p("Croq'Lune", "Food", 46.128))).toBe(false);
		expect(same(p("Pharmacie des Trois-Comètes", "Pharmacy"), p("Pharmacie de la Collégiale", "Pharmacy"))).toBe(false);
	});

	it("keeps the answer of most, and who says otherwise", () => {
		const v = vote({ Mapbox: "a", Here: "b", TomTom: "B", Esri: "c" }, (x: string) => x.toLowerCase())!;
		expect(v).toEqual({ value: "b", agree: ["Here", "TomTom"], differ: { Mapbox: "a", Esri: "c" } });
		// Between equal camps, the first stripe of the flag.
		expect(vote({ Esri: 1, TomTom: 2 }, (x) => x)!.value).toBe(2);
		expect(merge({}).length).toBe(0);
		expect(best({ Esri: p("Seul", "Food") }).name).toBe("Seul");
		expect(factsOf({ Esri: p("Seul", "Food") }).position!.agree).toEqual(["Esri"]);
	});

	it("fills an address from another", () => {
		expect(orElse({ line: "3 Place des Éclipses", city: "Sainte-Lune" }, { line: "autre", postcode: "96100", district: "Haute-Rive" })).toEqual({ line: "3 Place des Éclipses", city: "Sainte-Lune", postcode: "96100", district: "Haute-Rive" });
	});
});

describe("what is around a point", () => {
	// The church square of Sainte-Lune, a town that does not exist: its tiles and answers are made up (testdata/README.md).
	const point = { lat: 46.11799, lon: -0.42984 };
	const around = (service: Service, name: string) => {
		const file = readFileSync(new URL(`../../../testdata/tiles/${name}.mvt`, import.meta.url));
		return readTile(service, file.buffer.slice(file.byteOffset, file.byteOffset + file.byteLength) as ArrayBuffer, tileOf(point, service === "Esri" ? 16 : 17), point, "fr");
	};

	it("is told by each service, then once", () => {
		const [things, band] = parseTilequery(JSON.parse(readFileSync(new URL("../../../testdata/answers/tilequery.json", import.meta.url), "utf8")), "fr");
		const lists = { Mapbox: things, Here: around("Here", "here"), TomTom: around("TomTom", "tomtom"), Esri: around("Esri", "esri") };
		for (const [service, list] of Object.entries(lists)) {
			expect(list.length, service).toBeGreaterThanOrEqual(4);
			expect(list.every((n, i) => i === 0 || list[i - 1]!.distance <= n.distance)).toBe(true);
			expect(list.every((n) => n.distance <= (n.trait === "Locality" ? 1_000 : 60.5))).toBe(true);
			expect(list.some((n) => n.trait === "Road" && spelled(n.name!) === "place des eclipses"), service).toBe(true);
		}
		// The highest contour the point is inside of, and ten meters above it.
		expect(band).toEqual([40, 50]);
		const all = mergeNearby(Object.values(lists));
		expect(all.find((n) => n.trait === "Road" && folded(n.name!) === "place des eclipses")!.by).toEqual([...SERVICES]);
		expect(all.filter((n) => n.trait === "Building" && isHere(n)).map((n) => n.name)).toEqual(["Collégiale Sainte-Lune"]);
		expect(all.every((n) => Math.abs(quick(point, n.at!) - n.distance) < 2)).toBe(true);
		expect(all.filter((n) => n.trait === "Locality").length).toBe(1);
		expect(all.some((n) => n.name?.includes("SIL01"))).toBe(false);
		expect(usable("Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q")).toBe("Sillage Sainte-Lune-Parking-Arceau");
		expect(usable("Hôtel 1900")).toBe("Hôtel 1900");
	});

	it("has heights that are compared", () => {
		expect(metersOf(0x0186aa)).toBeCloseTo(1, 9);
		expect(metersOf(0)).toBeNull();
		const info = (extra: Partial<PointInfo>): PointInfo => ({ heights: {}, band: null, around: [], failed: {}, heard: [], waiting: false, ...extra });
		const h = heightOf(info({ heights: { Here: 9, TomTom: 8.2, Esri: 31 }, band: [0, 10] }))!;
		expect(h.value).toBe(9);
		expect(h.agree).toEqual(["Mapbox", "Here", "TomTom"]);
		expect(Object.keys(h.differ)).toEqual(["Esri"]);
		expect(heightOf(info({ band: [10, 20] }))).not.toBeNull();
		expect(heightOf(info({}))).toBeNull();
	});
});
