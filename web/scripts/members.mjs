#!/usr/bin/env node
// Who else may share a live position through the site: invites people, lists them, takes the invitation back. The
// owner's own phone is not one of them: it is linked with the password.
//
//   npm run members -- add <name> [--out <file>]
//   npm run members -- list
//   npm run members -- revoke <id>
//
//   --base <url>             the site (default: the first address of site.json)
//   --admin-key-file <path>  file with the admin key (default: maps.secrets.json, or .dev.vars for this machine);
//                            the key is never printed
//
// `add` prints the member's id and an invite link. The link carries the
// member's key, which exists nowhere else: send it privately. With
// `--out <file>` the link goes to that file (readable by you only) instead of
// the terminal.
import { existsSync, writeFileSync } from "node:fs";
import { parseArgs } from "node:util";
import { describe, fail, isLocal, loadProtocol, readSecret, relayOrigin, request } from "./common.mjs";
import { DEPLOY, LOCAL } from "./secrets.mjs";
import { site } from "./site.mjs";

if (site.public) {
	fail('This is a public site ("public" in site.json): it relays no position, and invites no one.');
}

const USAGE = `Usage:
  npm run members -- add <name> [--out <file>]
  npm run members -- list
  npm run members -- revoke <id>

Options:
  --base <url>             the site (default: the first address of site.json)
  --admin-key-file <path>  file with the admin key (default: maps.secrets.json, or .dev.vars for this machine)
  --out <file>             add: write the invite link to this file instead of printing it`;

let parsed;
try {
	parsed = parseArgs({
		allowPositionals: true,
		options: {
			base: { type: "string", default: `https://${site.domains[0]}` },
			"admin-key-file": { type: "string" },
			out: { type: "string" },
			help: { type: "boolean", short: "h" },
		},
	});
} catch (error) {
	fail(`${error.message}\n\n${USAGE}`, 2);
}
const { values, positionals } = parsed;
const [command, argument, ...extra] = positionals;
if (values.help) {
	console.log(USAGE);
	process.exit(0);
}
if (
	!["add", "list", "revoke"].includes(command) ||
	extra.length > 0 ||
	(command === "list") !== (argument === undefined)
) {
	fail(USAGE, 2);
}
if (values.out !== undefined && command !== "add") {
	fail("--out only applies to add.", 2);
}

const origin = relayOrigin(values.base);
const adminKey = readSecret(values["admin-key-file"] ?? (isLocal(origin) ? LOCAL : DEPLOY), "ADMIN_KEY");

async function admin(method, path, json) {
	let answer;
	try {
		answer = await request(origin, method, path, { bearer: adminKey, json });
	} catch (error) {
		fail(`Cannot reach ${origin}: ${describe(error)}`);
	}
	if (answer.status === 401) {
		fail(`${origin} refused the admin key.`);
	}
	if (answer.status === 503) {
		fail(`${origin} has no ADMIN_KEY configured.`);
	}
	return answer;
}

function when(ms) {
	if (ms === null || ms === undefined) {
		return "never";
	}
	const d = new Date(ms);
	const pad = (n) => String(n).padStart(2, "0");
	return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

if (command === "add") {
	const name = argument.trim();
	if (values.out !== undefined && existsSync(values.out)) {
		fail(`${values.out} already exists; choose another file.`, 2);
	}
	const { buildInvite } = await loadProtocol();
	const { status, body } = await admin("POST", "/api/v1/admin/members", { name });
	if (status !== 201) {
		fail(
			status === 400
				? "A name is 1 to 40 characters on one line."
				: `Adding the member failed: HTTP ${status} ${body?.error ?? ""}`,
		);
	}
	const link = buildInvite({ server: origin, key: body.key, name: body.name });
	console.log(`Member  ${body.id}  ${body.name}`);
	if (values.out === undefined) {
		console.log(`Invite  ${link}`);
		console.log("The link holds the member's key and cannot be shown again: send it privately.");
	} else {
		try {
			writeFileSync(values.out, `${link}\n`, { mode: 0o600, flag: "wx" });
		} catch (error) {
			fail(
				`Could not write ${values.out} (${error.code ?? error.message}). The key is lost: run "revoke ${body.id}" and add the member again.`,
			);
		}
		console.log(
			`Invite  written to ${values.out} (it holds the member's key: send it privately, then delete it)`,
		);
	}
} else if (command === "list") {
	const { status, body } = await admin("GET", "/api/v1/admin/members");
	if (status !== 200) {
		fail(`Listing members failed: HTTP ${status} ${body?.error ?? ""}`);
	}
	if (body.members.length === 0) {
		console.log("No members yet.");
	} else {
		const rows = [
			["ID", "NAME", "ADDED", "LAST USED", "LIVE SHARES", "STATUS"],
			...body.members.map((m) => [
				m.id,
				m.name,
				when(m.createdAt),
				when(m.lastUsedAt),
				String(m.activeShares),
				(m.revokedAt === null ? "active" : `revoked ${when(m.revokedAt)}`) + (m.owner ? " (yours)" : ""),
			]),
		];
		const widths = rows[0].map((_, column) =>
			Math.max(...rows.map((row) => [...row[column]].length)),
		);
		for (const row of rows) {
			console.log(
				row
					.map((cell, column) => cell + " ".repeat(widths[column] - [...cell].length))
					.join("  ")
					.trimEnd(),
			);
		}
	}
} else {
	const { status, body } = await admin(
		"DELETE",
		`/api/v1/admin/members/${encodeURIComponent(argument)}`,
	);
	if (status === 404) {
		fail(`No member has the id ${argument}.`);
	}
	if (status !== 200) {
		fail(`Revoking failed: HTTP ${status} ${body?.error ?? ""}`);
	}
	console.log(
		`Revoked ${argument}; ${body.endedShares} live share${body.endedShares === 1 ? "" : "s"} ended.`,
	);
	if (body.failedShares) {
		fail(
			`${body.failedShares} share${body.failedShares === 1 ? "" : "s"} could not be ended: run the command again.`,
		);
	}
}
