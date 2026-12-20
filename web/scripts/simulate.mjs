#!/usr/bin/env node
// Plays the phone: shares a way around a ring, so that the page of a live position can be looked at without one. The
// way, the addresses and the battery are made up: the ring is drawn around the point given, wherever that is.
//
//   npm run simulate -- --key-file <path> [options]
//
//   --key-file <path>  an invitation (npm run members -- add … --out), or a bare key
//   --base <url>       the site; needed with a bare key only
//   --name <text>      who is sharing (default: the name of the invitation)
//   --minutes <n>      how long the share lasts (default 15)
//   --always           a share without an end, until Ctrl-C
//   --interval <s>     seconds between positions (default 2)
//   --mode <how>       walk (default), cycle, drive or transit
//   --speed <m/s>      how fast (default: what is usual for the way of travelling)
//   --to <place>       where they are going; the share ends there, as the phone does
//   --from <m>         meters of the way that are already behind (it is 2600 m long)
//   --at <lat,lon>     the middle of the ring (default: an airfield turned into a park, where nobody lives)
//   --still            at rest, for half an hour already
//   --quiet <s>        sends nothing more after that many seconds, and lets the share run
//
// Prints the link to open, then one line per position. Ctrl-C ends the share.
import { parseArgs } from "node:util";
import { describe, fail, loadProtocol, readSecret, relayOrigin, request } from "./common.mjs";

const USAGE =
	"Usage: npm run simulate -- --key-file <path> [--base <url>] [--name <text>] [--minutes 15 | --always] [--interval 2] [--mode walk|cycle|drive|transit] [--speed <m/s>] [--to <place>] [--from <m>] [--at <lat,lon>] [--still] [--quiet <s>]";
/** Meters per second. */
const SPEEDS = { walk: 1.4, cycle: 4.6, drive: 9, transit: 7 };

let values;
try {
	({ values } = parseArgs({
		options: {
			base: { type: "string" },
			"key-file": { type: "string" },
			name: { type: "string" },
			minutes: { type: "string", default: "15" },
			always: { type: "boolean" },
			interval: { type: "string", default: "2" },
			mode: { type: "string", default: "walk" },
			speed: { type: "string" },
			to: { type: "string" },
			from: { type: "string", default: "0" },
			at: { type: "string", default: "52.4735,13.4025" },
			still: { type: "boolean" },
			quiet: { type: "string" },
			help: { type: "boolean", short: "h" },
		},
	}));
} catch (error) {
	fail(`${error.message}\n\n${USAGE}`, 2);
}
if (values.help) {
	console.log(USAGE);
	process.exit(0);
}
if (!values["key-file"]) {
	fail(USAGE, 2);
}
const minutes = Number(values.minutes);
const interval = Number(values.interval);
const speed = Number(values.speed ?? SPEEDS[values.mode]);
const quiet = values.quiet === undefined ? Number.POSITIVE_INFINITY : Number(values.quiet);
if (!Object.hasOwn(SPEEDS, values.mode)) {
	fail(`--mode is one of ${Object.keys(SPEEDS).join(", ")}.`, 2);
}
if (!(minutes > 0 && minutes <= 7 * 24 * 60) || !(interval >= 0.2) || !(speed > 0 && speed < 100) || !(Number(values.from) >= 0) || Number.isNaN(quiet)) {
	fail("--minutes is at most 10080, --interval at least 0.2 and --speed below 100; --from and --quiet are numbers.", 2);
}

const protocol = await loadProtocol();
const stored = readSecret(values["key-file"], "MEMBER_KEY");
const invite = stored.includes("#") ? protocol.parseInvite(stored) : null;
const memberKey = invite ? invite.key : stored;
if (!/^[A-Za-z0-9_-]{43}$/.test(memberKey)) {
	fail(`${values["key-file"]} holds neither a key nor an invitation.`);
}
if (!values.base && !invite) {
	fail(`--base is needed with a bare key.\n\n${USAGE}`, 2);
}
const origin = relayOrigin(values.base ?? invite.server);

// ----- the way -----

/** The way: once around a made-up ring of this many meters, from its northernmost point and with the sun. */
const RING_M = 2_600;
const EARTH_M = 6_371_008.8;
const rad = (degrees) => (degrees * Math.PI) / 180;
const [midLat, midLon] = values.at.split(",").map(Number);
if (!(Math.abs(midLat) <= 85) || !(Math.abs(midLon) <= 180)) {
	fail("--at is a latitude and a longitude, such as 52.4735,13.4025.", 2);
}

/** A hundred and twenty points of the ring, the first one again at the end. */
function ring() {
	const radius = RING_M / (2 * Math.PI);
	return Array.from({ length: 121 }, (_, i) => {
		const turn = (i / 120) * 2 * Math.PI;
		return { lat: midLat + ((radius * Math.cos(turn)) / EARTH_M) * (180 / Math.PI), lon: midLon + ((radius * Math.sin(turn)) / (EARTH_M * Math.cos(rad(midLat)))) * (180 / Math.PI) };
	});
}
/** What stands for the streets along it, each from so many meters: none of them exists. */
const STREETS = [
	[0, "North Path"],
	[650, "East Path"],
	[1300, "South Path"],
	[1950, "West Path"],
];

/** East and north, in meters, from one point to another near it. */
const apart = (a, b) => [EARTH_M * rad(b.lon - a.lon) * Math.cos(rad((a.lat + b.lat) / 2)), EARTH_M * rad(b.lat - a.lat)];

const way = ring();
const along = [0];
for (let i = 1; i < way.length; i++) {
	along.push(along[i - 1] + Math.hypot(...apart(way[i - 1], way[i])));
}
const LENGTH_M = along.at(-1);

/** Where they are after so many meters, with the scatter of a phone's position. */
function placeAt(meters) {
	const m = Math.min(LENGTH_M, Math.max(0, meters));
	const i = Math.max(1, along.findIndex((d) => d >= m));
	const part = (m - along[i - 1]) / (along[i] - along[i - 1] || 1);
	const [from, to] = [way[i - 1], way[i]];
	const [east, north] = apart(from, to);
	const scatter = () => ((Math.random() - 0.5) * 3) / 111_320;
	const [, street] = STREETS.findLast(([start]) => start <= m);
	return {
		lat: from.lat + (to.lat - from.lat) * part + scatter(),
		lon: from.lon + (to.lon - from.lon) * part + scatter(),
		course: ((Math.atan2(east, north) * 180) / Math.PI + 360) % 360,
		address: `${street}, Ring Park`,
	};
}

const round = (value, digits) => Number(value.toFixed(digits));

// ----- the share -----

let answer;
try {
	answer = await request(origin, "GET", "/api/v1/me", { bearer: memberKey });
} catch (error) {
	fail(`Cannot reach ${origin}: ${describe(error)}`);
}
if (answer.status !== 200) {
	fail(answer.status === 401 ? `${origin} does not know this key (or it was revoked).` : `${origin} answered HTTP ${answer.status}.`);
}
const name = values.name ?? answer.body.name;

const secret = protocol.newSecret();
const writeToken = protocol.newToken();
const share = await protocol.deriveShare(secret);
const startedAt = Date.now();
const expiresAt = values.always ? null : startedAt + Math.round(minutes * 60_000);
const created = await request(origin, "PUT", `/api/v1/shares/${share.id}`, {
	bearer: memberKey,
	json: { writeTokenHash: await protocol.hashToken(writeToken), expiresAt },
});
if (created.status !== 201) {
	fail(`Creating the share failed: HTTP ${created.status} ${created.body?.error ?? ""}`);
}
console.log(`Sharing as ${name} ${values.always ? "until stopped" : `for ${minutes} min`}, a position every ${interval} s. Ctrl-C ends the share.`);
console.log(`Link: ${protocol.shareLink(origin, secret, answer.body.live ?? "/")}`);

let seq = 0;
let travelled = Number(values.from);
let back = false;
let timer;
let stopping = false;

async function stop(why = "Share ended.") {
	if (stopping) {
		return;
	}
	stopping = true;
	clearTimeout(timer);
	try {
		const ended = await request(origin, "DELETE", `/api/v1/shares/${share.id}`, { bearer: writeToken });
		console.log(ended.status === 204 ? why : `The share was already over (HTTP ${ended.status}).`);
	} catch (error) {
		console.error(`Could not end the share (${describe(error)}); it ends by itself.`);
	}
	process.exit(0);
}
process.on("SIGINT", () => stop());
process.on("SIGTERM", () => stop());

async function tick() {
	const now = Date.now();
	if (now - startedAt > quiet * 1000) {
		console.log("Silent from now on; the share runs on until its end, or Ctrl-C.");
		timer = setInterval(() => {}, 60_000);
		return;
	}
	const pace = values.still ? 0 : speed * (0.85 + Math.random() * 0.3);
	travelled += (back ? -1 : 1) * pace * interval;
	// Without a place to go, they come and go.
	if (!values.to && (travelled > LENGTH_M || travelled < 0)) {
		back = !back;
	}
	const there = values.to !== undefined && !values.still && travelled >= LENGTH_M - 5;
	const place = placeAt(travelled);
	const payload = {
		v: 1,
		seq,
		t: now,
		sent: now,
		lat: round(place.lat, 6),
		lon: round(place.lon, 6),
		acc: round(3 + Math.random() * 4, 1),
		alt: 8,
		...(values.still ? { still: startedAt - 30 * 60_000 } : { spd: round(pace, 2), crs: round((place.course + (back ? 180 : 0)) % 360, 0), mode: values.mode }),
		src: "satellite",
		addr: place.address,
		town: "Ring Park",
		country: "France",
		name,
		bat: Math.max(1, 87 - Math.floor((now - startedAt) / 180_000)),
		chg: false,
		...(values.to ? { dest: values.to, ...(values.still ? {} : { eta: there ? now : now + Math.round(((LENGTH_M - travelled) / speed) * 1000) }) } : {}),
	};
	try {
		const sealed = await protocol.encryptUpdate(share.key, share.id, payload);
		const { status, body } = await request(origin, "POST", `/api/v1/shares/${share.id}/updates`, { bearer: writeToken, json: { seq, ...sealed } });
		if (status === 404) {
			console.log("The share is over (its time is up, or the key was revoked).");
			process.exit(0);
		}
		if (status !== 200) {
			fail(`The relay refused position ${seq}: HTTP ${status} ${body?.error ?? ""}`);
		}
		console.log(`#${seq}  ${payload.lat.toFixed(5)}, ${payload.lon.toFixed(5)}  ${(payload.spd ?? 0).toFixed(1)} m/s  ${place.address.split(",")[0]}  ·  ${body.viewers} watching`);
		seq += 1;
		if (there) {
			await stop(`Arrived: ${values.to}. Share ended.`);
		}
	} catch (error) {
		// The phone keeps going through a tunnel; so does this.
		console.error(`Position ${seq} not sent (${describe(error)}); trying again.`);
	}
	if (!stopping) {
		timer = setTimeout(tick, interval * 1000);
	}
}
await tick();
