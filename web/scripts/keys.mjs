#!/usr/bin/env node
// Gathers the keys of the services where the Android app reads them too (the folder `keys/` of the project, or the one
// `keys.dir` names in local.properties), and puts them in maps.secrets.json for the deployment. They are never shown.
//
//   npm run keys                          for the site
//   npm run keys -- --dev                 for the local server only
//   npm run keys -- --from <folder>       from another folder, which may be given more than once
//   npm run keys -- --only mapbox,here    these services and no other: the rest are switched off
import { existsSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { parseArgs } from "node:util";
import { DEPLOY, LOCAL, readSecrets, web, writeSecrets } from "./secrets.mjs";
import { site } from "./site.mjs";

const FILES = { MAPBOX_TOKEN: "mapbox.api", HERE_KEY: "here.api", TOMTOM_KEY: "tomtom.api", ESRI_KEY: "arcgis.api", YELP_KEY: "yelp.api", TRIPADVISOR_KEY: "tripadvisor.api", ACCUWEATHER_KEY: "accuweather.api", GROK_KEY: "grok.api" };
const project = join(web, "..");
const properties = join(project, "local.properties");
const set = existsSync(properties) ? /^keys\.dir=(.+)$/m.exec(readFileSync(properties, "utf8"))?.[1]?.trim() : undefined;
const { values: asked } = parseArgs({ options: { dev: { type: "boolean" }, from: { type: "string", multiple: true }, only: { type: "string" } } });
/** Where the keys are looked for: the folders named, else the same one as the app's build reads (app/build.gradle.kts). */
const folders = asked.from?.length ? asked.from.map((given) => resolve(given)) : [resolve(project, set ?? "keys")];
/** The services asked for by the names of their files, when not all are wanted. */
const only = asked.only?.split(",").map((name) => name.trim().toLowerCase()).filter(Boolean);
const known = Object.values(FILES).map((file) => file.replace(/\.api$/, ""));
const unknown = (only ?? []).filter((name) => !known.includes(name));
if (unknown.length > 0) {
	console.error(`--only names ${unknown.join(", ")}: the services are ${known.join(", ")}.`);
	process.exit(1);
}

/** The first line that is neither blank nor a comment, as the app reads it; from the first folder that has the file. */
function key(name) {
	const file = folders.map((folder) => join(folder, name)).find((path) => existsSync(path));
	const line = file && readFileSync(file, "utf8").split("\n").map((l) => l.replace(/^\uFEFF/, "").trim()).find((l) => l !== "" && !l.startsWith("#"));
	return line && /^[A-Za-z0-9_.-]+$/.test(line) && !line.startsWith("your_") ? line : null;
}

const path = asked.dev ? LOCAL : DEPLOY;
const secrets = readSecrets(path);
let missing = 0;
for (const [name, file] of Object.entries(FILES)) {
	if (only && !only.includes(file.replace(/\.api$/, ""))) {
		// Left out on purpose: whatever was there before goes.
		missing += 1;
		secrets[name] = "";
		continue;
	}
	const value = key(file);
	if (value === null) {
		missing += 1;
		console.warn(`${file}: not found. Its service will be off.`);
		// Every secret the Worker declares has to be there, if only empty.
		secrets[name] ??= "";
		continue;
	}
	if (name === "MAPBOX_TOKEN" && !value.startsWith("pk.")) {
		console.error("mapbox.api holds a secret token (sk.). The map is drawn in the browser, which may only be given a public one (pk.).");
		process.exit(1);
	}
	secrets[name] = value;
}
secrets.PASSWORD ??= "";
// A public site has no password to choose, which is when the key of the invitations is made (password.mjs): it has none.
if (site.public) {
	secrets.ADMIN_KEY ??= "";
}
writeSecrets(path, secrets);
console.log(`${Object.keys(FILES).length - missing} keys are in place${secrets.PASSWORD === "" && !site.public ? "; no password yet: npm run password" : ""}.`);
