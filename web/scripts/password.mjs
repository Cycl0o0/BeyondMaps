#!/usr/bin/env node
// Chooses the password of the site. It is asked for twice, shown nowhere and kept nowhere: what is written, in
// maps.secrets.json, is what the server needs to recognise it. Deploying then makes it the one in use, and signs out
// every browser and leaves the linked phones as they are.
//
//   npm run password            for the site
//   npm run password -- --dev   for the local server only
import { randomBytes } from "node:crypto";
import { DEPLOY, LOCAL, readSecrets, writeSecrets } from "./secrets.mjs";
import { site } from "./site.mjs";

const { derivePassword, ITERATIONS } = await import("../shared/account.ts");
const { hashToken } = await import("../shared/protocol.ts");

const SHORTEST = 10;
const local = process.argv.includes("--dev");

if (site.public) {
	console.error('This is a public site ("public" in site.json): anyone may use it, and it has no password.');
	process.exit(2);
}
if (!process.stdin.isTTY) {
	console.error("Run this in a terminal: the password is typed, never given as a parameter or a file.");
	process.exit(2);
}

/** Reads a line without showing it. The terminal is told to keep quiet before anything is asked, and until the end. */
function ask(question) {
	return new Promise((resolve) => {
		const { stdin } = process;
		stdin.setRawMode(true);
		stdin.setEncoding("utf8");
		stdin.resume();
		process.stdout.write(question);
		let typed = "";
		const read = (chunk) => {
			// An arrow or another key of no meaning here is a few characters, which would go into the password unseen.
			for (const character of chunk.replace(/\u001b(?:\[[0-9;?]*[ -/]*[@-~]|O?.)/g, "")) {
				if (character === "\r" || character === "\n") {
					stdin.pause();
					stdin.off("data", read);
					process.stdout.write("\n");
					resolve(typed);
					return;
				}
				if (character === "\u0003" || character === "\u0004") {
					stdin.setRawMode(false);
					process.stdout.write("\n");
					process.exit(130);
				}
				if (character === "\u007f" || character === "\b") {
					typed = [...typed].slice(0, -1).join("");
				} else if (character >= " ") {
					typed += character;
				}
			}
		};
		stdin.on("data", read);
	});
}

process.on("exit", () => process.stdin.setRawMode(false));

const password = await ask("New password: ");
const length = [...password.normalize("NFKC")].length;
if (length < SHORTEST) {
	console.error(`Too short: ${SHORTEST} characters at least. A few words in a row are easier to keep than a puzzle.`);
	process.exit(1);
}
if (/^(.)\1*$/u.test(password) || /^(?:0?123456789?0?|azertyuiop|qwertyuiop|motdepasse|password)+\d*$/i.test(password)) {
	console.error("That is among the first anyone would try. Choose another.");
	process.exit(1);
}
if ((await ask("Again: ")) !== password) {
	console.error("They are not the same. Nothing was changed.");
	process.exit(1);
}
const salt = randomBytes(16).toString("base64url");
const { proof } = await derivePassword(password, { salt, iterations: ITERATIONS });
const path = local ? LOCAL : DEPLOY;
const secrets = readSecrets(path);
secrets.PASSWORD = JSON.stringify({ salt, iterations: ITERATIONS, proofHash: await hashToken(proof) });
secrets.ADMIN_KEY ??= randomBytes(32).toString("base64url");
writeSecrets(path, secrets);
console.log(local ? "Done: the local server uses it from its next start." : "Done. `npm run keys` if it was never run, then `npm run deploy` to put it in use.");
