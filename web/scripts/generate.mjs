#!/usr/bin/env node
// Takes from the Android app what both have in common, so that it is never drawn or written twice: the colors of every
// theme, the icons, the texts in both languages, and HERE's style and letters. Run it again after a change there.
import { cpSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const web = join(dirname(fileURLToPath(import.meta.url)), "..");
const android = join(web, "../app/src");
const kotlin = join(android, "main/java/org/beyondmaps");
const read = (path) => readFileSync(path, "utf8");
const write = (path, text) => {
	mkdirSync(dirname(join(web, path)), { recursive: true });
	writeFileSync(join(web, path), text);
	console.log(`${path}  ${text.length}`);
};
const NOTE = "Made by scripts/generate.mjs from the Android app. Do not change it here.";

// ----- colors: palette/palettes.json, which the Android build writes (./gradlew :palette:record) -----
{
	const record = JSON.parse(read(join(web, "../palette/palettes.json")));
	const channels = (color) => [1, 3, 5].map((i) => Number.parseInt(color.slice(i, i + 2), 16));
	/** By night the light of Mapbox Standard leaves about half of a ground's color: measured on its screens. */
	const NIGHT_LIGHT = 0.5;
	const lit = (color) => `#${channels(color).map((v) => Math.round(v * NIGHT_LIGHT).toString(16).padStart(2, "0")).join("")}`;
	// The ink and the paper of the day, which no theme changes.
	const { text: INK, card: WHITE } = record.palettes.find((p) => p.id === record.default).light;
	const palettes = record.palettes.map((p) => ({ ...p, light: { ...p.light, ground: p.light.map.land }, dark: { ...p.dark, ground: lit(p.dark.map.land) } }));

	// What the styles need of a theme, by the names they know it under.
	const kebab = (name) => name.replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`);
	const tokens = (s) => [
		...Object.entries(s).filter(([, v]) => typeof v === "string").map(([k, v]) => [k === "ground" ? "land" : kebab(k), v]),
		...s.stripes.map((v, i) => [`stripe-${i + 1}`, v]),
		["puck", s.map.puck],
		// To let them through: rgb(var(--puck-rgb) / 0.3).
		["puck-rgb", channels(s.map.puck).join(" ")],
		["absent-rgb", channels(s.absent).join(" ")],
		// For what does not turn with the night.
		["always-dark", INK],
		["always-light", WHITE],
	];
	const modes = ["light", "dark"];
	const of = Object.fromEntries(palettes.map((p) => [p.id, Object.fromEntries(modes.map((m) => [m, tokens(p[m])]))]));
	const first = of[record.default];
	// What every theme says alike is said once.
	const shared = new Set(first.light.map(([name]) => name).filter((name) => modes.every((m) => new Set(palettes.map((p) => Object.fromEntries(of[p.id][m])[name])).size === 1)));
	const lines = (set, own, tabs) => set.filter(([name]) => shared.has(name) !== own).map(([name, value]) => `${tabs}--${name}: ${value};`).join("\n");
	const blocks = (set, own, day, night, system) =>
		`${day} {\n${own ? "" : "\tcolor-scheme: light;\n"}${lines(set.light, own, "\t")}\n}\n\n${night} {\n${own ? "" : "\tcolor-scheme: dark;\n"}${lines(set.dark, own, "\t")}\n}\n\n@media (prefers-color-scheme: dark) {\n\t${system} {\n${own ? "" : "\t\tcolor-scheme: dark;\n"}${lines(set.dark, own, "\t\t")}\n\t}\n}\n`;
	write(
		"shared/generated/tokens.css",
		[
			`/* ${NOTE} */\n\n/* What every theme has in common. The last block of each is for before a script has said which: as the system is. */\n${blocks(first, false, ':root,\n[data-theme="light"]', '[data-theme="dark"]', ":root:not([data-theme])")}`,
			`/* ${record.default}, and wherever no theme is named. */\n${blocks(first, true, ":root", '[data-theme="dark"]', ":root:not([data-theme])")}`,
			...palettes.filter((p) => p.id !== record.default).map((p) => `/* ${p.id} */\n${blocks(of[p.id], true, `[data-palette="${p.id}"]`, `[data-palette="${p.id}"][data-theme="dark"]`, `[data-palette="${p.id}"]:not([data-theme])`)}`),
		].join("\n"),
	);
	// Apart from the themes: the pages anyone opens need these two, and not the whole table.
	write("shared/generated/inks.ts", `// ${NOTE}\n\n/** The ink and the paper of the day, which no theme changes. */\nexport const INK = ${JSON.stringify(INK)};\nexport const WHITE = ${JSON.stringify(WHITE)};\n`);
	write(
		"shared/generated/palettes.ts",
		`// ${NOTE}\nimport type { Palette } from "../palette.ts";\n\n/** The theme of a site that names none. */\nexport const DEFAULT = ${JSON.stringify(record.default)};\n\nexport const ids = ${JSON.stringify(palettes.map((p) => p.id))} as const;\n\nexport type PaletteId = (typeof ids)[number];\n\nexport const palettes: Record<PaletteId, Palette> = {\n${palettes.map((p) => `\t${p.id}: ${JSON.stringify(p)},`).join("\n")}\n};\n`,
	);
}

// ----- icons: ui/Icons.kt -----
{
	const icons = read(join(kotlin, "ui/Icons.kt"));
	const all = [...icons.matchAll(/val (\w+) by icon\("\w+", "([^"]+)"/g)].map((m) => [m[1], m[2]]);
	const pairs = (kind) => [...icons.matchAll(new RegExp(`${kind}\\.(\\w+) -> (\\w+)`, "g"))].map((m) => [m[1], m[2]]);
	write(
		"shared/generated/icons.ts",
		`// ${NOTE}\n// Phosphor icons (MIT, licenses/phosphor.txt), in a square of 256.\n${all.map(([name, path]) => `export const ${name} =\n\t"${path}";`).join("\n")}\n`,
	);
	write(
		"app/generated/kinds.ts",
		`// ${NOTE}\nimport * as icons from "../../shared/generated/icons.ts";\n\nexport const ofKind = {\n${pairs("Kind").map(([k, v]) => `\t${k}: icons.${v},`).join("\n")}\n} as const;\n\nexport const ofMode = {\n${pairs("TravelMode").map(([k, v]) => `\t${k}: icons.${v},`).join("\n")}\n} as const;\n`,
	);
}

// ----- texts: res/values and res/values-fr -----
{
	const unescape = (text) =>
		text
			.replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
			.replace(/\\u([0-9a-fA-F]{4})/g, (_, h) => String.fromCharCode(Number.parseInt(h, 16)))
			.replace(/\\n/g, "\n").replace(/\\(['"@?\\])/g, "$1")
			// `%1$s` and `%d` become {0}, {1}…
			.replace(/%(\d)\$[sd]/g, (_, n) => `{${Number(n) - 1}}`).replace(/%[sd]/g, "{0}").replace(/%%/g, "%");
	const parse = (folder) => {
		const xml = read(join(android, `main/res/${folder}/strings.xml`));
		return {
			texts: Object.fromEntries([...xml.matchAll(/<string name="(\w+)"[^>]*>([\s\S]*?)<\/string>/g)].map((m) => [m[1], unescape(m[2])])),
			plurals: Object.fromEntries(
				[...xml.matchAll(/<plurals name="(\w+)">([\s\S]*?)<\/plurals>/g)].map((m) => [m[1], Object.fromEntries([...m[2].matchAll(/<item quantity="(\w+)">([\s\S]*?)<\/item>/g)].map((i) => [i[1], unescape(i[2])]))]),
			),
		};
	};
	const en = parse("values");
	const fr = parse("values-fr");
	const missing = Object.keys(en.texts).filter((k) => !(k in fr.texts));
	console.log("texts only in English:", missing.join(", ") || "none");
	const dump = (set) => JSON.stringify(set, null, "\t");
	write("app/generated/texts.en.ts", `// ${NOTE}\nexport const texts = ${dump(en.texts)} as const;\n\nexport const plurals = ${dump(en.plurals)} as const;\n`);
	write("app/generated/texts.fr.ts", `// ${NOTE}\nexport const texts = ${dump({ ...Object.fromEntries(missing.map((k) => [k, en.texts[k]])), ...fr.texts })} as const;\n\nexport const plurals = ${dump(fr.plurals)} as const;\n`);
}

// ----- the words of map data: core/MapWords.kt -----
{
	const words = read(join(kotlin, "core/MapWords.kt"));
	const pairs = (name) => Object.fromEntries([...new RegExp(`val ${name} = mapOf\\(([\\s\\S]*?)\\n?\\s*\\)\\n`).exec(words)[1].matchAll(/"([^"]+)" to "([^"]+)"/g)].map((m) => [m[1], m[2]]));
	write("app/generated/mapwords.ts", `// ${NOTE}\nexport const english: Record<string, string> = ${JSON.stringify(pairs("ENGLISH"), null, "\t")};\n\nexport const french: Record<string, string> = ${JSON.stringify(pairs("FRENCH"), null, "\t")};\n`);
}

// ----- files taken as they are -----
rmSync(join(web, "public/app/here"), { recursive: true, force: true });
mkdirSync(join(web, "public/app"), { recursive: true });
cpSync(join(android, "main/assets/here"), join(web, "public/app/here"), { recursive: true });
