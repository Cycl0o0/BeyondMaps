// What the deployment is given, kept in one file git does not see and no one else can read. Shared by password.mjs and
// keys.mjs: each writes its own part and leaves the other's.
import { chmodSync, existsSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

export const web = join(dirname(fileURLToPath(import.meta.url)), "..");
/** For `npm run deploy`. */
export const DEPLOY = join(web, "maps.secrets.json");
/** For `npm run dev` and the local server. */
export const LOCAL = join(web, ".dev.vars");

export function readSecrets(path) {
	if (!existsSync(path)) {
		return {};
	}
	const text = readFileSync(path, "utf8");
	if (path.endsWith(".json")) {
		return JSON.parse(text);
	}
	return Object.fromEntries(
		text
			.split("\n")
			.map((line) => /^([A-Z_]+)=(['"]?)(.*)\2$/.exec(line.trim()))
			.filter(Boolean)
			.map((m) => [m[1], m[3]]),
	);
}

export function writeSecrets(path, secrets) {
	const text = path.endsWith(".json") ? `${JSON.stringify(secrets, null, "\t")}\n` : `${Object.entries(secrets).map(([k, v]) => `${k}='${v}'`).join("\n")}\n`;
	writeFileSync(path, text, { mode: 0o600 });
	// The mode above is for a new file only.
	chmodSync(path, 0o600);
}
