import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { skyShown } from "../../app/core/ask.ts";
import { hm, hmIn, offsetIn } from "../../app/core/format.ts";
import { distance } from "../../app/core/geodesy.ts";
import type { LatLon } from "../../app/core/latlon.ts";
import { cell, dayAt, daysAhead, degrees, expected, halfOf, hourAt, hoursAhead, labelOf, sameCell, skyOf, whole } from "../../app/core/weather.ts";
import { type Failure, ServiceError } from "../../app/data/http.ts";
import { type Asked, dayOf, hourOf, nowOf, outlookOf, placeOf, Weather } from "../../app/data/weather.ts";

/**
 * The weather, as the app's own tests read it (WeatherTest.kt). The answers have AccuWeather's shape, with a place and
 * figures made up for these tests: its terms let its own data be kept two weeks, and a test stays longer than that.
 */
const text = (name: string) => readFileSync(new URL(`../../../testdata/answers/accuweather_${name}.json`, import.meta.url), "utf8");
const json = (name: string) => JSON.parse(text(name));

/** 2026-12-19 at 08:00 in Paris. */
const EIGHT = 1_797_663_600_000;
const at = (hours: number) => EIGHT + Math.trunc(hours * 3600) * 1000;

const hours = (json("hours") as unknown[]).flatMap((h) => hourOf(h) ?? []);
const days = outlookOf(json("days"))!.days;

describe("what the app decides of the weather", () => {
	it("has one of its pictures for each of AccuWeather's", () => {
		const unused = [9, 10, 27, 28];
		for (let icon = 1; icon <= 44; icon++) {
			if (unused.includes(icon)) expect(skyOf(icon), String(icon)).toBeNull();
			else expect(skyOf(icon), String(icon)).not.toBeNull();
		}
		for (const never of [0, 45, null, undefined]) expect(skyOf(never)).toBeNull();
		expect([1, 6, 12, 15, 22, 26, 33, 38].map(skyOf)).toEqual(["Sun", "SunCloud", "Rain", "Storm", "Snow", "Ice", "Moon", "MoonCloud"]);
		// By night, the rain and the storms are drawn as by day.
		expect([40, 42].map(skyOf)).toEqual(["Rain", "Storm"]);
	});

	it("asks by the square", () => {
		const point = { lat: 46.118, lon: -0.4298 };
		const middle = cell(point);
		expect(middle).toEqual({ lat: 46.125, lon: -0.425 });
		// Anywhere in the square, the same middle; next to it, another.
		expect(cell({ lat: 46.1001, lon: -0.4499 })).toEqual(middle);
		expect(cell({ lat: 46.1499, lon: -0.4001 })).toEqual(middle);
		expect(cell({ lat: 46.1501, lon: -0.4298 })).toEqual({ lat: 46.175, lon: -0.425 });
		expect(cell({ lat: 46.118, lon: -0.4501 })).toEqual({ lat: 46.125, lon: -0.475 });
		expect(sameCell(point, { lat: 46.1001, lon: -0.4499 })).toBe(true);
		expect(sameCell(point, { lat: 46.1501, lon: -0.4298 })).toBe(false);
		expect(sameCell(point, null)).toBe(false);
		// The middle of a square is its own middle.
		expect(cell(middle)).toEqual(middle);
		// The middle is never far: under four kilometers here.
		expect(distance(point, middle)).toBeLessThan(4_000);
		// South of the equator and west of Greenwich, squares go the same way.
		expect(cell({ lat: -33.8688, lon: 151.2093 })).toEqual({ lat: -33.875, lon: 151.225 });
		expect(cell({ lat: 0.0001, lon: -0.0001 })).toEqual({ lat: 0.025, lon: -0.025 });
		// No square past the ends of the Earth.
		for (const p of [{ lat: 90, lon: 180 }, { lat: -90, lon: -180 }, { lat: 89.99, lon: 179.99 }]) {
			const c = cell(p);
			expect(Math.abs(c.lat) <= 90 && Math.abs(c.lon) <= 180, JSON.stringify(c)).toBe(true);
		}
	});

	it("reads degrees whole", () => {
		expect(degrees({ value: 7.4, unit: "C" })).toBe("7°");
		expect(degrees({ value: 7.5, unit: "C" })).toBe("8°");
		expect(degrees({ value: -0.4, unit: "C" })).toBe("0°");
		expect(degrees({ value: -2.6, unit: "C" })).toBe("\u22123°");
		expect(whole({ value: 18.5, unit: "km/h" })).toBe("19\u00A0km/h");
	});

	it("names a place with its town", () => {
		const place = placeOf(json("place"))!;
		expect(place).toEqual({ key: "9000001", name: "Vieux-Port", city: "Sainte-Lune", area: "Haute-Rive", country: "France", zone: "Europe/Paris" });
		// The town, not the part of it the middle of the square falls in.
		expect(labelOf(place)).toBe("Sainte-Lune");
		expect(labelOf({ ...place, city: null })).toBe("Vieux-Port, Haute-Rive");
		expect(labelOf({ ...place, city: null, area: null })).toBe("Vieux-Port");
		// A town that bears the name of what is around it is said once.
		expect(labelOf({ ...place, name: "Paris", city: null, area: "Paris" })).toBe("Paris");
		expect(placeOf(null)).toBeNull();
		expect(placeOf({ LocalizedName: "Nowhere" })).toBeNull();
	});

	it("reads what it is like now in the person's units", () => {
		const metric = nowOf(json("now")[0], false)!;
		expect(metric.at).toBe(EIGHT + 21 * 60_000);
		expect(metric.text).toBe("Averses");
		expect(metric.icon).toBe(12);
		expect(metric.daylight).toBe(false);
		expect(metric.temperature).toEqual({ value: 7.4, unit: "C" });
		expect(degrees(metric.feels!)).toBe("0°");
		expect(metric.humidity).toBe(88);
		expect(metric.wind).toEqual({ speed: { value: 18.5, unit: "km/h" }, from: "OSO", degrees: 248 });
		expect(metric.gust).toEqual({ value: 33.3, unit: "km/h" });
		expect(metric.uv).toBe(0);
		expect(metric.uvText).toBe("Minimum");
		expect(metric.visibility).toEqual({ value: 8, unit: "km" });
		expect(metric.cloud).toBe(95);
		expect(metric.pressure).toEqual({ value: 1004, unit: "mb" });
		// Its page, as it writes it.
		expect(metric.link).toBe("http://www.accuweather.com/fr/fr/vieux-port/9000001/current-weather/9000001");

		const imperial = nowOf(json("now")[0], true)!;
		expect(imperial.temperature).toEqual({ value: 45, unit: "F" });
		expect(imperial.wind!.speed).toEqual({ value: 11.5, unit: "mi/h" });
		expect(imperial.pressure).toEqual({ value: 29.65, unit: "inHg" });
		// Its words do not depend on the units.
		expect(imperial.text).toBe(metric.text);
	});

	it("takes what is missing for missing, not for a failure", () => {
		const bare = { EpochTime: 1797664860, WeatherText: "Nuageux", WeatherIcon: 7, Temperature: { Metric: { Value: 9.0, Unit: "C" } } };
		const now = nowOf(bare, false)!;
		expect(degrees(now.temperature)).toBe("9°");
		expect([now.feels, now.wind, now.humidity, now.link]).toEqual([null, null, null, null]);
		// Without a temperature, a sky or an hour, there is nothing to show.
		expect(nowOf({ EpochTime: 1797664860, WeatherText: "Nuageux", WeatherIcon: 7 }, false)).toBeNull();
		expect(nowOf({ WeatherText: "Nuageux", WeatherIcon: 7, Temperature: { Metric: { Value: 9.0, Unit: "C" } } }, false)).toBeNull();
		// Asked in the other units, the same answer has no figure.
		expect(nowOf(bare, true)).toBeNull();
		// Whatever comes instead of an answer is no answer.
		for (const odd of [null, undefined, 3, "text", [], { Temperature: 9 }]) expect(nowOf(odd, false)).toBeNull();
	});

	it("follows only the address of a page", () => {
		const bare = { EpochTime: 1797664860, WeatherText: "Nuageux", WeatherIcon: 7, Temperature: { Metric: { Value: 9.0, Unit: "C" } } };
		expect(nowOf({ ...bare, MobileLink: "https://m.accuweather.com/fr/x" }, false)!.link).toBe("https://m.accuweather.com/fr/x");
		// The second one when the first is none.
		expect(nowOf({ ...bare, MobileLink: "javascript:alert(1)", Link: "http://www.accuweather.com/fr/x" }, false)!.link).toBe("http://www.accuweather.com/fr/x");
		for (const no of ["javascript:alert(1)", "data:text/html,x", "//elsewhere.example/x", "/fr/x", "www.accuweather.com", "https://", 7]) expect(nowOf({ ...bare, Link: no }, false)!.link, String(no)).toBeNull();
		expect(outlookOf({ Headline: { Text: "Rien", Link: "javascript:alert(1)" }, DailyForecasts: json("days").DailyForecasts })!.link).toBeNull();
	});

	it("reads the hours to come", () => {
		// Thirteen in the answer; one lost its temperature.
		expect(json("hours")).toHaveLength(13);
		expect(hours).toHaveLength(12);
		expect(hours[0]!.at).toBe(at(1));
		expect(hours.at(-1)!.at).toBe(at(12));
		expect(hours[0]!.text).toBe("Averses");
		expect(hours[0]!.temperature).toEqual({ value: 7.6, unit: "C" });
		expect(hours[0]!.chance).toBe(80);
		expect(hours[0]!.daylight).toBe(true);
		expect(hours.at(-1)!.daylight).toBe(false);
		expect(hourOf(json("hours_imperial")[0])!.temperature.unit).toBe("F");
	});

	it("reads the days to come", () => {
		const outlook = outlookOf(json("days"))!;
		expect(outlook.headline).toBe("Averses jusqu'en début d'après-midi");
		expect(outlook.link).toBe("http://www.accuweather.com/fr/fr/vieux-port/9000001/daily-weather-forecast/9000001");
		expect(days).toHaveLength(5);
		const today = days[0]!;
		expect(today.date).toBe("2026-12-19");
		// A day of AccuWeather begins at seven.
		expect(today.from).toBe(at(-1));
		expect(degrees(today.low)).toBe("6°");
		expect(degrees(today.high)).toBe("11°");
		expect(today.day.text).toBe("Averses le matin");
		expect(today.day.chance).toBe(81);
		expect(today.night.icon).toBe(35);
		expect(degrees(days[3]!.low)).toBe("\u22123°");
		expect(days[3]!.day.text).toBe("Neige, 2 à 4 cm");
		// Its day until seven in the evening, then its night until the next morning.
		expect(halfOf(today, at(10.9))).toBe(today.day);
		expect(halfOf(today, at(11))).toBe(today.night);
		expect(halfOf(today, at(22.9))).toBe(today.night);
		expect(outlookOf({ Headline: { Text: "Rien" }, DailyForecasts: [] })).toBeNull();
		// A day that is on no calendar is no day.
		const first = json("days").DailyForecasts[0];
		expect(dayOf(first)).not.toBeNull();
		expect(dayOf({ ...first, Date: "2026-02-30T07:00:00+01:00" })).toBeNull();
		expect(dayOf({ ...first, Date: "demain" })).toBeNull();
	});

	it("tells what is expected at a moment", () => {
		// Within an hour: that hour.
		expect(hourAt(hours, at(1))).toBe(hours[0]);
		expect(hourAt(hours, at(1.99))).toBe(hours[0]);
		expect(hourAt(hours, at(2))).toBe(hours[1]);
		expect(hourAt(hours, at(12.99))).toBe(hours[11]);
		// What is left of the hour before the first is told by the first.
		expect(hourAt(hours, at(0.4))).toBe(hours[0]);
		expect(hourAt(hours, at(-0.1))).toBeNull();
		expect(hourAt(hours, at(13))).toBeNull();
		expect(hourAt([], at(1))).toBeNull();

		expect(dayAt(days, at(-1))).toBe(days[0]);
		// After midnight, the night still belongs to the day before.
		expect(dayAt(days, at(22.5))).toBe(days[0]);
		expect(dayAt(days, at(23))).toBe(days[1]);
		expect(dayAt(days, at(-1.1))).toBeNull();
		expect(dayAt(days, at(-1 + 5 * 24))).toBeNull();

		// The hours while they reach, then the half of a day, then nothing.
		expect(expected(hours, days, at(4.5))).toMatchObject({ by: "hour", hour: hours[3], icon: hours[3]!.icon, text: hours[3]!.text });
		expect(expected(hours, days, at(14))).toEqual({ by: "day", day: days[0], half: days[0]!.night, icon: days[0]!.night.icon, text: days[0]!.night.text, chance: 12 });
		expect(expected(hours, days, at(-1 + 3 * 24 + 5))).toMatchObject({ by: "day", icon: 22, text: "Neige, 2 à 4 cm" });
		expect(expected(hours, days, at(6 * 24))).toBeNull();
		// Without hours, the day answers alone.
		expect(expected([], days, at(4.5))).toMatchObject({ by: "day", day: days[0], half: days[0]!.day });
	});

	it("does not show what is over", () => {
		expect(hoursAhead(hours, at(1.5))).toHaveLength(12);
		expect(hoursAhead(hours, at(2))).toEqual(hours.slice(1));
		expect(hoursAhead(hours, at(4.2), 4)).toEqual(hours.slice(3, 7));
		expect(hoursAhead(hours, at(13))).toEqual([]);
		expect(daysAhead(days, at(0))).toEqual(days);
		expect(daysAhead(days, at(23))).toEqual(days.slice(1));
	});

	it("tells an hour on the clock of its place", () => {
		expect(hmIn(EIGHT, "Europe/Paris")).toBe("08:00");
		expect(hmIn(EIGHT + 21 * 60_000, "America/New_York")).toBe("02:21");
		expect(hmIn(EIGHT, "Asia/Kolkata")).toBe("12:30");
		expect(hmIn(EIGHT, "Pacific/Kiritimati")).toBe("21:00");
		expect(offsetIn("Europe/Paris", EIGHT)).toBe(60);
		// In summer its clock is an hour further.
		expect(offsetIn("Europe/Paris", Date.UTC(2026, 6, 1, 12))).toBe(120);
		expect(offsetIn("America/New_York", EIGHT)).toBe(-300);
		expect(offsetIn("Asia/Kolkata", EIGHT)).toBe(330);
		// A zone nobody knows, or none: the clock of this computer.
		expect(offsetIn("Nowhere/Land", EIGHT)).toBeNull();
		expect(hmIn(EIGHT, "Nowhere/Land")).toBe(hm(EIGHT));
		expect(hmIn(EIGHT, null)).toBe(hm(EIGHT));
	});

	it("tells the assistant that the weather is shown, and nothing of it", () => {
		const told = JSON.stringify(skyShown("Lyon"));
		expect(skyShown("Lyon")).toMatchObject({ shown: true, place: "Lyon" });
		expect(skyShown(null).place).toBe("the point asked for");
		// No figure, no sky, no name of AccuWeather's: only the name the app already had.
		expect(told).not.toMatch(/\d/);
		expect(Object.keys(skyShown("Lyon")).sort()).toEqual(["note", "place", "shown"]);
	});
});

// ----- what is asked of AccuWeather, and how often -----

/** The way to AccuWeather, played: every request is noted, and answered from the files or as [refuse] says. */
function world(language = "fr") {
	const w = {
		time: EIGHT,
		imperial: false,
		refuse: null as Failure | null,
		sea: false,
		/** How long ago the answers were given: the browser gives again what it kept. */
		kept: 0,
		asked: [] as { path: string; query: Record<string, unknown> }[],
		weather: null as unknown as Weather,
		again: () => new Weather(language, () => w.imperial, ask, () => w.time),
		get paths() {
			return w.asked.map((a) => a.path);
		},
	};
	const ask: Asked = async (path, query) => {
		w.asked.push({ path, query: { ...query } });
		// As over a network: the answer comes later.
		await Promise.resolve();
		if (w.refuse) throw new ServiceError(w.refuse, "AccuWeather");
		const metric = query.metric !== false;
		const value = path.includes("/geoposition/") ? (w.sea ? null : json("place")) : path.startsWith("currentconditions/") ? json("now") : path.includes("/hourly/") ? json(metric ? "hours" : "hours_imperial") : json(metric ? "days" : "days_imperial");
		return { value, at: w.time - w.kept };
	};
	w.weather = w.again();
	return w;
}

const centre: LatLon = { lat: 46.118, lon: -0.4298 };

async function failure(act: () => Promise<unknown>): Promise<Failure> {
	try {
		await act();
	} catch (error) {
		if (error instanceof ServiceError) return error.failure;
		throw error;
	}
	throw new Error("answered");
}

describe("what is asked of AccuWeather", () => {
	it("learns the square, not the point", async () => {
		const w = world();
		expect((await w.weather.place(centre)).name).toBe("Vieux-Port");
		expect(w.asked).toEqual([{ path: "locations/v1/cities/geoposition/search", query: { q: "46.125,-0.425", language: "fr-fr" } }]);
		// Nothing of the point itself, and no key: the server of this site adds its own.
		expect(JSON.stringify(w.asked)).not.toMatch(/46\.11|0\.429|key/i);
	});

	it("is asked once for a square", async () => {
		const w = world();
		const first = await w.weather.place(centre);
		expect(await w.weather.place({ lat: 46.1011, lon: -0.4033 })).toBe(first);
		expect(w.asked).toHaveLength(1);
		await w.weather.place({ lat: 46.2, lon: -0.4298 });
		expect(w.asked).toHaveLength(2);
		// In the other language its name may differ: it is asked for apart.
		const english = world("en");
		await english.weather.place(centre);
		expect(english.asked[0]!.query.language).toBe("en-us");
	});

	it("is asked once by the map and the card that ask at the same time", async () => {
		const w = world();
		const [a, b] = await Promise.all([w.weather.place(centre), w.weather.place({ lat: 46.1011, lon: -0.4033 })]);
		expect(a).toBe(b);
		expect(w.asked).toHaveLength(1);
		const [x, y] = await Promise.all([w.weather.now(a), w.weather.now(a), w.weather.hours(a)]);
		expect(x).toBe(y);
		expect(w.paths).toEqual(["locations/v1/cities/geoposition/search", "currentconditions/v1/9000001", "forecasts/v1/hourly/12hour/9000001"]);
	});

	it("costs one request to look twice", async () => {
		const w = world();
		const place = await w.weather.place(centre);
		expect(w.weather.known(centre)).toBeNull();
		const now = await w.weather.now(place);
		expect(await w.weather.now(place)).toBe(now);
		expect(w.weather.known({ lat: 46.11, lon: -0.41 })).toEqual({ place, now });
		expect(w.weather.known({ lat: 46.2, lon: -0.41 })).toBeNull();
		await w.weather.hours(place);
		await w.weather.hours(place);
		await w.weather.days(place);
		await w.weather.days(place);
		expect(w.paths).toEqual(["locations/v1/cities/geoposition/search", "currentconditions/v1/9000001", "forecasts/v1/hourly/12hour/9000001", "forecasts/v1/daily/5day/9000001"]);
		expect(w.asked[1]!.query).toEqual({ details: true, language: "fr-fr" });
		expect(w.asked[2]!.query).toEqual({ metric: true, language: "fr-fr" });
		expect(w.asked[3]!.query).toEqual({ metric: true, details: true, language: "fr-fr" });

		// Twenty minutes later the conditions are asked again; the hours after thirty, the days after sixty.
		w.time += 21 * 60_000;
		expect(w.weather.known(centre)).toBeNull();
		await w.weather.now(place);
		await w.weather.hours(place);
		await w.weather.days(place);
		expect(w.asked).toHaveLength(5);
		w.time += 10 * 60_000;
		await w.weather.hours(place);
		await w.weather.days(place);
		expect(w.asked).toHaveLength(6);
		w.time += 30 * 60_000;
		await w.weather.days(place);
		expect(w.asked).toHaveLength(7);
		// The place itself serves thirteen days: its terms allow fourteen.
		w.time += 12 * 24 * 3_600_000;
		await w.weather.place(centre);
		expect(w.asked).toHaveLength(7);
		w.time += 24 * 3_600_000;
		await w.weather.place(centre);
		expect(w.asked).toHaveLength(8);
	});

	it("takes an answer the browser kept for as old as it is", async () => {
		const w = world();
		const place = await w.weather.place(centre);
		// The page is opened again: the browser gives the conditions it had, fifteen minutes old.
		w.kept = 15 * 60_000;
		await w.weather.now(place);
		expect(w.weather.known(centre)).not.toBeNull();
		// Five minutes more make twenty: it is asked again, not kept twenty minutes from when it was read.
		w.time += 5 * 60_000;
		expect(w.weather.known(centre)).toBeNull();
		w.kept = 0;
		await w.weather.now(place);
		expect(w.paths.filter((p) => p.startsWith("currentconditions/"))).toHaveLength(2);
		// On a clock that is off, an answer dated after now, or before what could be kept, counts from when it is read.
		for (const off of [-45 * 60_000, 45 * 60_000]) {
			const other = world();
			const there = await other.weather.place(centre);
			other.kept = off;
			await other.weather.now(there);
			other.time += 19 * 60_000;
			expect(other.weather.known(centre), String(off)).not.toBeNull();
			other.time += 60_000;
			expect(other.weather.known(centre), String(off)).toBeNull();
		}
	});

	it("gives another answer in other units", async () => {
		const w = world();
		const place = await w.weather.place(centre);
		expect((await w.weather.hours(place))[0]!.temperature.unit).toBe("C");
		expect((await w.weather.now(place)).temperature.unit).toBe("C");
		w.imperial = true;
		expect((await w.weather.hours(place))[0]!.temperature.unit).toBe("F");
		expect(w.asked.at(-1)!.query.metric).toBe(false);
		expect((await w.weather.now(place)).temperature.unit).toBe("F");
		expect((await w.weather.days(place)).days[0]!.high.unit).toBe("F");
		// Back to the first units within the half hour: what was kept still serves.
		w.imperial = false;
		const before = w.asked.length;
		expect((await w.weather.hours(place))[0]!.temperature.unit).toBe("C");
		expect(w.asked).toHaveLength(before);
	});

	it("names a refusal, and does not keep it", async () => {
		const w = world();
		const place = await w.weather.place(centre);
		for (const named of ["KeyRefused", "Forbidden", "RateLimited", "ServerError", "OverAllowance", "OverDay", "NoKey", "Offline"] as const) {
			w.refuse = named;
			expect(await failure(() => w.weather.now(place))).toBe(named);
		}
		expect(w.weather.known(centre)).toBeNull();
		// Once it answers again, it is asked again.
		w.refuse = null;
		expect((await w.weather.now(place)).text).toBe("Averses");
		expect(w.asked).toHaveLength(10);
	});

	it("says so where AccuWeather has no place", async () => {
		const w = world();
		w.sea = true;
		expect(await failure(() => w.weather.place({ lat: 40, lon: -30 }))).toBe("NotFound");
		// And asks again the next time: nothing was kept.
		w.sea = false;
		expect((await w.weather.place({ lat: 40, lon: -30 })).key).toBe("9000001");
		expect(w.asked).toHaveLength(2);
	});

	it("writes a place's number so that it stays one part of the address", async () => {
		const w = world();
		const odd = { ...(await w.weather.place(centre)), key: "9/../x?y" };
		await w.weather.now(odd);
		expect(w.paths.at(-1)).toBe("currentconditions/v1/9%2F..%2Fx%3Fy");
	});
});
