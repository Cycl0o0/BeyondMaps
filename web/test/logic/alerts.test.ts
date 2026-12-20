import { readFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { type Alert, concernOf, plain, sortAlerts, titleOf } from "../../app/core/alerts.ts";

/** The same messages as the app's tests (AlertsTest.kt): some thirty of three made-up networks, on the evening of 17 December 2026 (testdata/README.md). */
const all = (JSON.parse(readFileSync(new URL("../../../testdata/answers/alerts.json", import.meta.url), "utf8")) as { town: string; lines: string[]; headerText: string; descriptionText: string; effect?: string; cause?: string; impactPeriod: { start?: string; end?: string }[] }[]).map((o) => ({
	town: o.town,
	lines: o.lines,
	alert: {
		title: titleOf(o.headerText),
		text: plain(o.descriptionText),
		effect: o.effect ?? null,
		cause: o.cause ?? null,
		periods: o.impactPeriod.map((p) => ({ from: p.start ? Date.parse(p.start) : null, to: p.end ? Date.parse(p.end) : null })),
		url: null,
	} satisfies Alert,
}));

const evening = Date.parse("2026-12-17T21:00:00Z");
const concern = (title: string, stops: string[], headsign: string | null = null, from = evening) => concernOf(all.find((a) => a.alert.title.includes(title))!.alert, { stops, headsign, from, to: from + 1_200_000 });

describe("the messages of the networks", () => {
	it("leaves most of them to others", () => {
		const here = all.filter((a) => concernOf(a.alert, { stops: ["Nulle Part Ici"], headsign: null, from: evening, to: evening + 1_200_000 }) === "Here");
		expect(here.map((a) => a.alert.title)).toEqual(["Courses non assurées", "Grève du 17/12"]);
	});

	it("brings those of a stop of the ride", () => {
		expect(concern("Report de l'arrêt Lavoir", ["Nadir", "Lavoir"])).toBe("Here");
		expect(concern("itinéraire scindé", ["Zénith", "Aurore"])).toBe("Here");
		expect(concern("Tram T1 : perturbations", ["Perséides", "Voie Lactée"])).toBe("Here");
		expect(concern("Tram T1 : perturbations", ["Port des Syzygies", "Éclipses"])).toBe("Aside");
		// A strike at one end of the line: the rest of it runs as usual, the message says so.
		expect(concern("Ligne R2 : grève locale", ["Gare de Sainte-Lune", "Les Quatre-Vents"])).toBe("Aside");
		expect(concern("Ligne R2 : grève locale", ["Les Quatre-Vents", "Val-d'Aurore", "Clair-de-Terre"])).toBe("Here");
		// Lifts out of order change nothing to when one arrives.
		expect(concern("ASCENSEURS", ["Éclipses", "Marées"])).toBe("Aside");
	});

	it("leaves those of the other way", () => {
		const moved = "Arrêt Éclipses déplacé";
		expect(concern(moved, ["Marées", "Éclipses"], "Observatoire")).toBe("Here");
		expect(concern(moved, ["Éclipses", "Marées"], "Port des Syzygies")).toBe("Aside");
		expect(concern("Bus 12", ["Zénith", "Apogée"], "Gare de Sainte-Lune")).toBe("Here");
		expect(concern("Bus 12", ["Apogée", "Zénith"], "Capitainerie")).toBe("Aside");
		// To the terminus is only how the way is called: it says nothing of that stop.
		expect(concern("Bus 12", ["Capitainerie", "Gare de Sainte-Lune"], "Gare de Sainte-Lune")).toBe("Aside");
	});

	it("tells each at its time", () => {
		expect(concern("Grève du 19/12", ["Grand Quai"])).toBe("Later");
		expect(concern("Manifestations 19/12", ["Sémaphore"])).toBe("Later");
		expect(concern("Vacances 2026", ["Gare de Sainte-Lune"])).toBe("Later");
		// The last trains of the week: before half past eleven they run, after it they do not.
		const works = "R2 : Sainte-Lune ↔ Clair-de-Terre 07/12-01/01";
		expect(concern(works, ["Gare de Sainte-Lune", "Clair-de-Terre"])).toBe("Later");
		expect(concern(works, ["Gare de Sainte-Lune", "Clair-de-Terre"], null, Date.parse("2026-12-17T22:40:00Z"))).toBe("Here");
		// Over.
		expect(concern("Grève du 17/12", ["Grand Quai"], null, Date.parse("2026-12-18T08:00:00Z"))).toBeNull();
		// On Saturdays, and the 17th is a Thursday.
		expect(concern("Marché des Marées", ["Marées"])).toBe("Aside");
	});

	it("keeps one of each, ours first", () => {
		// The ten messages of one tram line of Port-Solstice.
		const line = all.filter((a) => a.lines.includes("B") && a.town === "Port-Solstice").map((a) => a.alert);
		expect(line).toHaveLength(10);
		const told = sortAlerts([...line, ...line], { stops: ["Grand Quai", "Sémaphore"], headsign: null, from: evening, to: evening + 600_000 });
		expect(told).toHaveLength(line.length);
		expect(told[0]!.alert.title).toBe("Grève du 17/12");
		expect(told.map((t) => t.concern)).toEqual(["Here", ...line.slice(1).map(() => "Later")]);
	});

	it("reads web pages as text", () => {
		expect(plain("<p>Ligne R2 - l&#8217;offre<br><br>Pr&#233;voir&nbsp;3 trains sur 4</p>")).toBe("Ligne R2 - l’offre\nPrévoir 3 trains sur 4");
		expect(plain("<ul><li>Ligne A</li><li>Ligne&#32;B</li></ul>")).toBe("• Ligne A\n• Ligne B");
		expect(plain("Sainte-Lune <-> Clair-de-Terre &amp; Port-Solstice")).toBe("Sainte-Lune ↔ Clair-de-Terre & Port-Solstice");
		expect(titleOf("🟠 Manifestations 19/12 : perturbations ⚠️")).toBe("Manifestations 19/12 : perturbations");
		expect(plain("&inconnu;")).toBe("&inconnu;");
	});
});
