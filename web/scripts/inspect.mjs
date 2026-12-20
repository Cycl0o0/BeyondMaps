#!/usr/bin/env node
// Looks through what is about to go online, after the build and before the upload (`npm run deploy`), and stops it when
// something is there that should not be: a key, a file anyone could read that belongs behind the password, a file the
// server would not know how to give. It also stops a site that does not say whose it is (site.json).
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join, relative } from "node:path";
import { capFor, DOORS } from "../shared/products.ts";
import { DEPLOY, LOCAL, readSecrets, web } from "./secrets.mjs";
import { hasOwn, site, unset } from "./site.mjs";

const output = join(web, ".cloudflare/output/v1");
const assets = join(output, "workers/default/assets");
if (!existsSync(assets)) {
	console.error("There is no build to look through: npm run build.");
	process.exit(1);
}

const files = readdirSync(output, { recursive: true, withFileTypes: true }).filter((entry) => entry.isFile()).map((entry) => join(entry.parentPath, entry.name));
const trouble = [];

// What must be nowhere in it, by its name: the value itself is never shown.
const secrets = [DEPLOY, LOCAL].flatMap((path) => Object.entries(readSecrets(path))).flatMap(([name, value]) => (name === "PASSWORD" && value ? [[name, JSON.parse(value).proofHash], ["the salt of the password", JSON.parse(value).salt]] : [[name, value]]));
for (const path of files) {
	const text = readFileSync(path, "latin1");
	for (const [name, value] of secrets) {
		if (value.length >= 12 && text.includes(value)) {
			trouble.push(`${relative(output, path)} holds ${name}`);
		}
	}
	if (path.startsWith(assets) && text.includes(homedir())) {
		trouble.push(`${relative(output, path)} names a folder of this computer`);
	}
}

// What anyone can have is in `open/`, and by its name: the pages, the owner's picture, the word to the robots.
const PUBLIC = /^(?:(?:app|live|join|login|spot)\.html|robots\.txt|(?:open|app)\/.+)$/;
const names = files.filter((path) => path.startsWith(assets)).map((path) => relative(assets, path));
for (const name of names) {
	if (!PUBLIC.test(name) && `/${name}` !== site.owner.picture) {
		trouble.push(`${name} is in no known place`);
	}
	if (name.endsWith(".map")) {
		trouble.push(`${name} is the source of a script`);
	}
}
for (const name of names.filter((n) => /^open\/.*\.(?:m?js|css)$/.test(n))) {
	const text = readFileSync(join(assets, name), "utf8");
	// Only the app goes to the services, and to the vault.
	if (/\/api\/(?:maps|photo)\/|\/api\/v1\/(?:vault|usage|map)\b/.test(text)) {
		trouble.push(`${name} is a part of the app, in front of the password`);
	}
	// And what is open needs nothing that is not.
	for (const [, wanted] of text.matchAll(/["'`(](?:\.\.)?\/?(app\/[\w.-]+\.(?:m?js|css|webp))/g)) {
		trouble.push(`${name} needs ${wanted}, behind the password`);
	}
}
// The server knows the readers of the tiles by their names (TILE_READER in src/pages.ts).
for (const [maker, reader] of [["Mapbox", /^open\/mapbox-gl-worker-[\w-]+\.js$/], ["OpenStreetMap", /^open\/maplibre-gl-worker-[\w-]+\.mjs$/]]) {
	if (!names.some((name) => reader.test(name))) {
		trouble.push(`the reader of the tiles of ${maker} has another name than src/pages.ts expects`);
	}
}

// A site that is still the example's is somebody else's: it has no address to go to.
if (!hasOwn()) {
	trouble.push("there is no site.json yet: copy site.example.json and say whose site this is (README.md)");
} else {
	trouble.push(...unset(site).map((line) => `site.json: ${line}`));
}

// A site of one's own opens with its password. A public one has none, and anyone is given its map.
const given = readSecrets(DEPLOY);
if (!site.public && !given.PASSWORD) {
	trouble.push("there is no password yet: npm run password");
} else if (!given.MAPBOX_TOKEN) {
	trouble.push("there is no key of the maps yet: npm run keys");
}

if (trouble.length > 0) {
	console.error(`Not to be put online:\n${[...new Set(trouble)].map((line) => `  ${line}`).join("\n")}`);
	process.exit(1);
}
console.log(`${names.length} files looked through: no key in them${site.public ? "." : ", and the app is behind the password."}`);

// What a public site lets anyone ask with the keys it was given: said before it is online, by the names of the services only.
if (site.public) {
	const KEYS = { mapbox: ["MAPBOX_TOKEN", "Mapbox"], here: ["HERE_KEY", "HERE"], tomtom: ["TOMTOM_KEY", "TomTom"], esri: ["ESRI_KEY", "Esri"], yelp: ["YELP_KEY", "Yelp"], tripadvisor: ["TRIPADVISOR_KEY", "Tripadvisor"], accuweather: ["ACCUWEATHER_KEY", "AccuWeather"], grok: ["GROK_KEY", "Topo (xAI)"] };
	const state = (door) => (!given[KEYS[door][0]] ? "off" : DOORS[door] && capFor(site, DOORS[door]) === 0 ? "shut" : "open");
	const named = (wanted) => Object.keys(KEYS).filter((door) => state(door) === wanted).map((door) => (wanted === "open" && DOORS[door] ? `${KEYS[door][1]} (${capFor(site, DOORS[door]).toLocaleString("en")}${door === "tripadvisor" ? " in all" : " a month"})` : KEYS[door][1])).join(", ") || "none";
	console.log(
		[
			`This is a public site: anyone may use ${site.domains[0]} without a password, with the keys it is given.`,
			`  open     ${named("open")}`,
			`  no key   ${named("off")}`,
			`  shut     ${named("shut")}${named("shut") === "none" ? "" : '   (no number in "caps")'}`,
			`  maps     ${site.maps.join(", ")}`,
			`  It stops at ${Math.round(site.share * 100)} % of what each service gives free in a month, and at the numbers of "caps".`,
		].join("\n"),
	);
}
