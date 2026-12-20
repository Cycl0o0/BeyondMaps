// Shared by the command-line tools in this directory. Node 22.18 or later:
// they load ../shared/protocol.ts as it is.
import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";

export function fail(message, code = 1) {
	console.error(message);
	process.exit(code);
}

/** The protocol module the page and the tests use. */
export async function loadProtocol() {
	try {
		return await import("../shared/protocol.ts");
	} catch (error) {
		if (error?.code === "ERR_UNKNOWN_FILE_EXTENSION") {
			fail(`Node ${process.versions.node} cannot load TypeScript files. Use Node 22.18 or later.`);
		}
		throw error;
	}
}

/**
 * A secret kept in a file: the value of `name` in a JSON object or in a
 * `NAME=value` line (the formats `cf deploy --secrets-file` and `.dev.vars`
 * use), or else the first line that is not a comment.
 */
export function readSecret(path, name) {
	let text;
	try {
		text = readFileSync(path, "utf8");
	} catch (error) {
		fail(`Cannot read ${path}: ${error.code ?? error.message}`);
	}
	const trimmed = text.trim();
	if (trimmed.startsWith("{")) {
		try {
			const value = JSON.parse(trimmed)[name];
			if (typeof value === "string" && value !== "") {
				return value;
			}
		} catch {
			// Not JSON after all.
		}
		fail(`${path} has no ${name}.`);
	}
	const lines = trimmed
		.split(/\r?\n/)
		.map((line) => line.trim())
		.filter((line) => line !== "" && !line.startsWith("#"));
	const assignment = lines.find((line) => line.startsWith(`${name}=`));
	const value = (assignment ? assignment.slice(name.length + 1) : (lines[0] ?? "")).replace(
		/^(["'])(.*)\1$/,
		"$2",
	);
	if (value === "" || (!assignment && /^[A-Z_]+=/.test(value))) {
		fail(`${path} has no ${name}.`);
	}
	return value;
}

/** Whether an address is that of this very machine, where the site is tried out. */
export function isLocal(base) {
	return URL.canParse(base) && ["localhost", "127.0.0.1", "[::1]"].includes(new URL(base).hostname);
}

/** The origin of the relay, or an error for anything that is not HTTPS (HTTP is fine for this machine). */
export function relayOrigin(base) {
	let url;
	try {
		url = new URL(base);
	} catch {
		fail(`Not a URL: ${base}`, 2);
	}
	if (url.protocol !== "https:" && !(url.protocol === "http:" && isLocal(base))) {
		fail(`Refusing ${url.origin}: keys are only sent over HTTPS (or to this machine).`, 2);
	}
	return url.origin;
}

const USER_AGENT = "BeyondMaps-tools/1";

/**
 * The same request through curl. Cloudflare's bot rules on a zone can
 * challenge Node's own HTTP client whatever it says it is, while they let
 * curl through when it names itself. Nothing secret goes on the command
 * line, where other programs could read it: curl takes it all from its
 * standard input.
 */
function requestWithCurl(url, method, headers, body) {
	const quote = (text) => `"${text.replaceAll("\\", "\\\\").replaceAll('"', '\\"')}"`;
	const config = [
		`url = ${quote(url)}`,
		`request = ${quote(method)}`,
		`user-agent = ${quote(USER_AGENT)}`,
		...Object.entries(headers).map(([name, value]) => `header = ${quote(`${name}: ${value}`)}`),
		...(body === undefined ? [] : [`data = ${quote(body)}`]),
		"silent",
		"show-error",
		"max-time = 20",
		`write-out = "\\n%{http_code}"`,
	].join("\n");
	const result = spawnSync("curl", ["--config", "-"], { input: config, encoding: "utf8" });
	if (result.error || result.status !== 0) {
		return null;
	}
	const cut = result.stdout.lastIndexOf("\n");
	const status = Number(result.stdout.slice(cut + 1));
	let parsed = null;
	try {
		parsed = JSON.parse(result.stdout.slice(0, cut));
	} catch {
		parsed = null;
	}
	return Number.isInteger(status) && status > 0 ? { status, body: parsed } : null;
}

/** A request to the relay; network failures end the program with a readable message. */
export async function request(origin, method, path, { bearer, json } = {}) {
	const headers = {};
	if (bearer !== undefined) {
		headers.Authorization = `Bearer ${bearer}`;
	}
	if (json !== undefined) {
		headers["Content-Type"] = "application/json";
	}
	const payload = json === undefined ? undefined : JSON.stringify(json);
	const init = {
		method,
		headers: { ...headers, "User-Agent": USER_AGENT },
		signal: AbortSignal.timeout(15_000),
	};
	if (payload !== undefined) {
		init.body = payload;
	}
	const response = await fetch(origin + path, init);
	if (response.status === 403 && response.headers.get("cf-mitigated") === "challenge") {
		// Not the relay's answer: Cloudflare stopped the request before it got there.
		const answer = requestWithCurl(origin + path, method, headers, payload);
		if (answer) {
			return answer;
		}
		fail(
			"Cloudflare challenged this request before it reached the relay, and curl is not there to make it instead. " +
				"Install curl, or exempt the relay's hostname from the zone's bot rules.",
		);
	}
	let body = null;
	if (response.status !== 204) {
		try {
			body = await response.json();
		} catch {
			body = null;
		}
	}
	return { status: response.status, body };
}

export function describe(error) {
	return error?.cause?.code ?? error?.cause?.message ?? error?.message ?? String(error);
}
