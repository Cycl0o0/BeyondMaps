// Writes the made-up answers and tiles of this folder: `node testdata/make.mjs`.
//
// Everything here is set in Sainte-Lune, a town that does not exist: its streets, its shops, its tram and the roads
// that leave it are invented, and so is every figure. Only the shape of each file is real: it is the one the service
// it is named after answers with. Nothing is random: two runs write the same bytes.

import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const FOLDER = dirname(fileURLToPath(import.meta.url));

// ----- Numbers and distances -----

/** Meters per degree of latitude, as the apps count them (core/Geodesy). */
const METERS_PER_DEGREE = 111_195.08;
const rad = (degrees) => (degrees * Math.PI) / 180;
const round = (value, digits = 0) => {
	const f = 10 ** digits;
	return Math.round(value * f) / f;
};

/** The middle of the town: the collegiate church on Place des Éclipses, and the middle of its tile of zoom 17. */
const MIDDLE = { lat: 46.11799, lon: -0.42984 };
const EAST = METERS_PER_DEGREE * Math.cos(rad(MIDDLE.lat));

/** The position [x] meters east and [y] meters north of the middle of the town. */
const at = (x, y) => ({ lat: MIDDLE.lat + y / METERS_PER_DEGREE, lon: MIDDLE.lon + x / EAST });
const rounded = (p, digits) => ({ lat: round(p.lat, digits), lon: round(p.lon, digits) });

/** Meters between two near positions, on a plane. */
const quick = (a, b) => Math.hypot((b.lon - a.lon) * Math.cos(rad((a.lat + b.lat) / 2)), b.lat - a.lat) * METERS_PER_DEGREE;
const lengthOf = (line) => line.slice(1).reduce((sum, p, i) => sum + quick(line[i], p), 0);

/** Degrees clockwise from north, from [a] to [b]. */
function bearing(a, b) {
	const [p1, p2, dl] = [rad(a.lat), rad(b.lat), rad(b.lon - a.lon)];
	const y = Math.sin(dl) * Math.cos(p2);
	const x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
	return ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360;
}

/** The turn from one bearing to the next, in -180..180: to the right when positive. */
const turnOf = (before, after) => ((after - before + 540) % 360) - 180;

/** A generator of numbers in 0..1 that always gives the same ones (mulberry32). */
function dice(seed) {
	let a = seed >>> 0;
	return () => {
		a = (a + 0x6d2b79f5) >>> 0;
		let t = a;
		t = Math.imul(t ^ (t >>> 15), t | 1);
		t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
		return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
	};
}

/** What the made-up identifiers are drawn from: another word gives other ones. */
const SEED = "sainte-lune 191";

/** An identifier that looks like one, from a text: the same text gives the same one. */
function token(text, length, alphabet = "0123456789abcdef") {
	let h = 2166136261;
	for (const c of SEED + text) h = Math.imul(h ^ c.codePointAt(0), 16777619) >>> 0;
	const next = dice(h);
	let out = "";
	for (let i = 0; i < length; i++) out += alphabet[Math.floor(next() * alphabet.length)];
	return out;
}

// ----- The ways lines are written -----

/** Google's polyline, at 5 or 6 decimals. */
function polyline(points, precision) {
	const factor = 10 ** precision;
	let out = "";
	let [lat, lon] = [0, 0];
	const write = (delta) => {
		let v = delta < 0 ? -2 * delta - 1 : 2 * delta;
		while (v >= 0x20) {
			out += String.fromCharCode((0x20 | (v & 0x1f)) + 63);
			v = Math.floor(v / 32);
		}
		out += String.fromCharCode(v + 63);
	};
	for (const p of points) {
		const [a, b] = [Math.round(p.lat * factor), Math.round(p.lon * factor)];
		write(a - lat);
		write(b - lon);
		[lat, lon] = [a, b];
	}
	return out;
}

const FLEXIBLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

/** HERE's flexible polyline, in two dimensions. */
function flexible(points, precision) {
	let out = "";
	const unsigned = (value) => {
		let v = value;
		while (v >= 0x20) {
			out += FLEXIBLE[0x20 | (v & 0x1f)];
			v = Math.floor(v / 32);
		}
		out += FLEXIBLE[v];
	};
	const signed = (v) => unsigned(v < 0 ? -2 * v - 1 : 2 * v);
	unsigned(1);
	unsigned(precision);
	const factor = 10 ** precision;
	let [lat, lon] = [0, 0];
	for (const p of points) {
		const [a, b] = [Math.round(p.lat * factor), Math.round(p.lon * factor)];
		signed(a - lat);
		signed(b - lon);
		[lat, lon] = [a, b];
	}
	return out;
}

/**
 * Esri's compressed geometry: numbers in base 32, each with its sign. The first is what the degrees are multiplied
 * by, the largest that keeps them in 32 bits; then x and y, each as the difference from the one before.
 */
function compressed(points) {
	const most = Math.max(...points.flatMap((p) => [Math.abs(p.lon), Math.abs(p.lat)]));
	const factor = Math.floor(2147483647 / most);
	const write = (v) => (v < 0 ? "-" : "+") + Math.abs(v).toString(32);
	let out = write(factor);
	let [x, y] = [0, 0];
	for (const p of points) {
		const [a, b] = [Math.round(p.lon * factor), Math.round(p.lat * factor)];
		out += write(a - x) + write(b - y);
		[x, y] = [a, b];
	}
	return out;
}

// ----- Vector tiles (Mapbox Vector Tile 2.1, the format of the four services) -----

function varint(value, out) {
	let v = value;
	while (v > 127) {
		out.push((v % 128) | 128);
		v = Math.floor(v / 128);
	}
	out.push(v);
}
const zigzag = (n) => (n < 0 ? -2 * n - 1 : 2 * n);
const utf8 = (text) => [...Buffer.from(text, "utf8")];

function field(number, wire, out) {
	varint(number * 8 + wire, out);
}
function bytes(number, content, out) {
	field(number, 2, out);
	varint(content.length, out);
	for (const b of content) out.push(b);
}

/** A number written on 8 bytes or on 4, where a service writes one so even for a whole value. */
class Real {
	constructor(value, size) {
		this.value = value;
		this.size = size;
	}
}
const double = (value) => new Real(value, 8);
const single = (value) => new Real(value, 4);

function tileValue(value) {
	const out = [];
	if (typeof value === "string") bytes(1, utf8(value), out);
	else if (typeof value === "boolean") {
		field(7, 0, out);
		out.push(value ? 1 : 0);
	} else if (value instanceof Real && value.size === 4) {
		const b = Buffer.alloc(4);
		b.writeFloatLE(value.value);
		field(2, 5, out);
		out.push(...b);
	} else if (value instanceof Real || !Number.isInteger(value)) {
		const b = Buffer.alloc(8);
		b.writeDoubleLE(value instanceof Real ? value.value : value);
		field(3, 1, out);
		out.push(...b);
	} else if (value < 0) {
		field(6, 0, out);
		varint(zigzag(value), out);
	} else {
		field(4, 0, out);
		varint(value, out);
	}
	return out;
}

const POINT = 1;
const LINE = 2;
const POLYGON = 3;

/** The drawing commands of a feature: its points, its lines or its rings, in the units of the tile. */
function tileGeometry(shape, parts) {
	const out = [];
	let [x, y] = [0, 0];
	const move = (p) => {
		out.push(zigzag(p[0] - x), zigzag(p[1] - y));
		[x, y] = p;
	};
	if (shape === POINT) {
		out.push(1 + parts.length * 8);
		for (const p of parts) move(p);
		return out;
	}
	for (const part of parts) {
		// A ring is closed by a command, not by its first point again.
		const points = shape === POLYGON && part.length > 1 && part[0][0] === part.at(-1)[0] && part[0][1] === part.at(-1)[1] ? part.slice(0, -1) : part;
		out.push(1 + 8);
		move(points[0]);
		out.push(2 + (points.length - 1) * 8);
		for (const p of points.slice(1)) move(p);
		if (shape === POLYGON) out.push(7 + 8);
	}
	return out;
}

/** One layer: its features are `{ shape, parts, properties, id? }`. */
function tileLayer(name, features, extent = 4096) {
	const keys = [];
	const values = [];
	const seen = new Map();
	const out = [];
	bytes(1, utf8(name), out);
	for (const f of features) {
		const tags = [];
		for (const [key, value] of Object.entries(f.properties)) {
			if (value === undefined || value === null) continue;
			if (!keys.includes(key)) keys.push(key);
			const signature = value instanceof Real ? `real${value.size}:${value.value}` : `${typeof value}:${value}`;
			if (!seen.has(signature)) {
				seen.set(signature, values.length);
				values.push(value);
			}
			tags.push(keys.indexOf(key), seen.get(signature));
		}
		const feature = [];
		if (f.id !== undefined) {
			field(1, 0, feature);
			varint(f.id, feature);
		}
		const packed = [];
		for (const t of tags) varint(t, packed);
		bytes(2, packed, feature);
		field(3, 0, feature);
		varint(f.shape, feature);
		const geometry = [];
		for (const g of tileGeometry(f.shape, f.parts)) varint(g, geometry);
		bytes(4, geometry, feature);
		bytes(2, feature, out);
	}
	for (const key of keys) bytes(3, utf8(key), out);
	for (const value of values) bytes(4, tileValue(value), out);
	field(5, 0, out);
	varint(extent, out);
	field(15, 0, out);
	varint(2, out);
	return out;
}

/** A tile from `[name, features]` pairs, in their order. */
function tile(layers) {
	const out = [];
	for (const [name, features] of layers) bytes(3, tileLayer(name, features), out);
	return Buffer.from(out);
}

/** Where a position falls on the square world: 0..1 to the east, 0..1 to the south. */
const world = (p) => [(p.lon + 180) / 360, 0.5 - Math.log(Math.tan(Math.PI / 4 + rad(p.lat) / 2)) / (2 * Math.PI)];
const tileOf = (p, z) => {
	const [x, y] = world(p);
	return { z, x: Math.floor(x * 2 ** z), y: Math.floor(y * 2 ** z) };
};

/** A position in the units of a tile: whole numbers, 4096 to a side. */
function inTile(id, p, extent = 4096) {
	const [x, y] = world(p);
	return [Math.round((x * 2 ** id.z - id.x) * extent), Math.round((y * 2 ** id.z - id.y) * extent)];
}

// ----- The town -----

const TOWN = "Sainte-Lune";
const POSTCODE = "96100";
const QUARTER = "Vieux-Port";
/** Its département and its region, which do not exist either: no French département has the number 96. */
const COUNTY = "Haute-Rive";
const REGION = "Pays de Sélène";
const COUNTRY = "France";

/** When the answers were given: a Thursday, at one in the afternoon in Paris. */
const NOW = Date.UTC(2026, 11, 17, 12, 0, 0);
/** A moment as the services write it in France in winter. */
const paris = (ms) => new Date(ms + 3_600_000).toISOString().slice(0, 19) + "+01:00";

/** Streets drawn with a ruler would look like no town: away from the church, they bend a little. */
function bent([x, y]) {
	const far = 1 - Math.exp(-(x * x + y * y) / 250 ** 2);
	return [x + far * (14 * Math.sin(y / 260) + 5 * Math.sin(y / 71)), y + far * (11 * Math.sin(x / 230) - 4 * Math.sin(x / 83))];
}
/** The position of a point of the plan, given in meters east and north of the church. */
const spot = (x, y) => at(...bent([x, y]));

/** Where every route of the town starts, on the quay, and where it ends, on the street of the shops. */
const START = [-330, -380];
const END = [395, 742];

/**
 * The streets, each from crossing to crossing on the plan. `main` is a road for cars at 50 km/h, `street` one at 30,
 * `walk` a street without cars and `steps` one for feet only.
 */
const STREETS = [
	["Quai des Syzygies", "main", [[-430, -380], START, [-250, -380], [-55, -380], [250, -380], [420, -380]]],
	["Rue des Marées", "street", [[-430, -210], [-250, -210], [-55, -210], [50, -210], [250, -210], [420, -210]]],
	["Rue du Périgée", "street", [[-430, -30], [-250, -30], [-55, -30]]],
	["Place des Éclipses", "walk", [[-55, -30], [50, -30]]],
	["Rue de l'Apogée", "street", [[50, -30], [250, -30], [420, -30]]],
	["Place des Éclipses", "walk", [[-55, 28], [20, 28], [50, 28]]],
	["Rue de la Lune-Rousse", "street", [[50, 28], [250, 28]]],
	["Cours des Équinoxes", "main", [[-430, 240], [-250, 240], [-55, 240], [50, 240], [250, 240], [420, 240]]],
	["Rue des Perséides", "street", [[-430, 480], [-55, 480], [50, 480], [250, 480], [420, 480]]],
	["Cours des Trois-Comètes", "main", [[-430, 742], [-55, 742], [250, 742], END, [420, 742]]],
	["Avenue de la Voie-Lactée", "main", [[-55, 960], [250, 960], [420, 960]]],
	["Allée des Noctiluques", "street", [[-250, 1166], [-55, 1166], [420, 1166]]],
	["Rue de la Petite-Ourse", "street", [[-430, -380], [-430, -210], [-430, -30], [-430, 240], [-430, 480], [-430, 742]]],
	["Rue du Gnomon", "street", [[-250, -380], [-250, -210], [-250, -30], [-250, 240]]],
	["Rue des Sélénites", "street", [[-55, -380], [-55, -210]]],
	["Rue des Sélénites", "walk", [[-55, -210], [-55, -30], [-55, 28], [-55, 240]]],
	["Rue des Sélénites", "street", [[-55, 240], [-55, 480], [-55, 742], [-55, 960], [-55, 1166]]],
	["Rue du Cadran-Solaire", "walk", [[50, -210], [50, -30], [50, 28], [50, 240]]],
	["Rue du Cadran-Solaire", "street", [[50, 240], [50, 480]]],
	["Passage du Halo", "steps", [[20, 28], [95, 105], [250, 240]]],
	["Rue de la Grande-Ourse", "street", [[250, -380], [250, -210], [250, -30], [250, 28], [250, 240], [250, 480], [250, 742], [250, 960]]],
	["Boulevard du Zénith", "main", [[420, -380], [420, -210], [420, -30], [420, 240], [420, 480], [420, 742], [420, 960], [420, 1166]]],
];

const keyOf = ([x, y]) => `${x},${y}`;

/** The crossings and what joins them. */
const EDGES = new Map();
for (const [name, kind, points] of STREETS) {
	for (let i = 1; i < points.length; i++) {
		const [a, b] = [points[i - 1], points[i]];
		const meters = Math.hypot(b[0] - a[0], b[1] - a[1]);
		for (const [from, to] of [[a, b], [b, a]]) {
			if (!EDGES.has(keyOf(from))) EDGES.set(keyOf(from), []);
			EDGES.get(keyOf(from)).push({ from, to, name, kind, meters });
		}
	}
}

/** Meters a second on each kind of street, by the way of travelling; none where it may not go. */
const PACE = {
	Walk: { main: 1.39, street: 1.39, walk: 1.39, steps: 1.3 },
	Cycle: { main: 4.6, street: 4.4, walk: 2.6 },
	// Away from the cars, as a quiet ride goes.
	Quiet: { main: 2.4, street: 4.9, walk: 4.2 },
	Drive: { main: 8.6, street: 5.6 },
};
/** What a turn costs, in seconds. */
const TURN = { Walk: 4, Cycle: 6, Quiet: 5, Drive: 11 };

/**
 * The quickest way from one crossing to another, as the streets it follows. [avoided] holds streets already taken by
 * another way: they count for more, which is how a second and a third way are found.
 */
function wayBetween(start, end, mode, avoided = new Map()) {
	const best = new Map([[keyOf(start), { cost: 0, via: null }]]);
	const open = [{ at: start, cost: 0, name: null }];
	while (open.length > 0) {
		open.sort((a, b) => a.cost - b.cost);
		const here = open.shift();
		if (here.cost > best.get(keyOf(here.at)).cost) continue;
		if (keyOf(here.at) === keyOf(end)) break;
		for (const edge of EDGES.get(keyOf(here.at)) ?? []) {
			const pace = PACE[mode][edge.kind];
			if (!pace) continue;
			const again = avoided.get(`${keyOf(edge.from)}>${keyOf(edge.to)}`) ?? 1;
			const cost = here.cost + (edge.meters / pace) * again + (here.name && here.name !== edge.name ? TURN[mode] : 0);
			const known = best.get(keyOf(edge.to));
			if (!known || cost < known.cost) {
				best.set(keyOf(edge.to), { cost, via: edge });
				open.push({ at: edge.to, cost, name: edge.name });
			}
		}
	}
	const edges = [];
	for (let k = keyOf(end); best.get(k)?.via; k = keyOf(best.get(k).via.from)) edges.unshift(best.get(k).via);
	return edges;
}

/** Up to three ways that differ: each new one is looked for with the streets of those before made three times longer. */
function waysBetween(start, end, mode) {
	const ways = [];
	const avoided = new Map();
	for (let i = 0; i < 3; i++) {
		const way = wayBetween(start, end, mode, avoided);
		const names = (w) => w.map((e) => `${keyOf(e.from)}>${keyOf(e.to)}`);
		const shared = (other) => way.filter((e) => names(other).includes(`${keyOf(e.from)}>${keyOf(e.to)}`)).reduce((sum, e) => sum + e.meters, 0);
		const meters = way.reduce((sum, e) => sum + e.meters, 0);
		if (ways.every((other) => shared(other) < 0.6 * meters)) ways.push(way);
		for (const e of way) for (const k of [`${keyOf(e.from)}>${keyOf(e.to)}`, `${keyOf(e.to)}>${keyOf(e.from)}`]) avoided.set(k, 3);
	}
	return ways;
}

/** The plan's points of a stretch, one every twenty meters or so: enough for its bends to show. */
function drawn(from, to, every = 22) {
	const count = Math.max(1, Math.round(Math.hypot(to[0] - from[0], to[1] - from[1]) / every));
	const out = [];
	for (let i = 0; i <= count; i++) out.push([from[0] + ((to[0] - from[0]) * i) / count, from[1] + ((to[1] - from[1]) * i) / count]);
	return out;
}

/**
 * A way as a line and its maneuvers: where each street begins, which way one turns into it, how far and how long it
 * is followed. Lengths are those of the line as it is written, to [digits] decimals: a route agrees with itself.
 */
function travel(edges, mode, digits = 5) {
	const line = [];
	const paces = [];
	const starts = [];
	for (const edge of edges) {
		const points = drawn(edge.from, edge.to).map((p) => rounded(at(...bent(p)), digits));
		if (line.length > 0) points.shift();
		if (starts.length === 0 || starts.at(-1).name !== edge.name) starts.push({ name: edge.name, kind: edge.kind, index: Math.max(0, line.length - 1) });
		for (let i = line.length === 0 ? 1 : 0; i < points.length; i++) paces.push(PACE[mode][edge.kind]);
		line.push(...points);
	}
	const along = [0];
	const clock = [0];
	const turns = new Set(starts.slice(1).map((s) => s.index));
	for (let i = 1; i < line.length; i++) {
		const meters = quick(line[i - 1], line[i]);
		along.push(along[i - 1] + meters);
		// What a turn costs is spent as one leaves it.
		clock.push(clock[i - 1] + meters / paces[i - 1] + (turns.has(i - 1) ? TURN[mode] : 0));
	}
	const steps = starts.map((s, i) => {
		const end = starts[i + 1]?.index ?? line.length - 1;
		const after = bearing(line[s.index], line[s.index + 1]);
		const before = s.index > 0 ? bearing(line[s.index - 1], line[s.index]) : after;
		return { name: s.name, kind: s.kind, index: s.index, end, meters: along[end] - along[s.index], seconds: clock[end] - clock[s.index], turn: turnOf(before, after), before, after };
	});
	return { line, along, clock, steps, meters: along.at(-1), seconds: clock.at(-1), mode };
}

/** How a turn is called, from its angle: `left`, `slight right`, `straight`… */
function turnName(degrees) {
	const side = degrees < 0 ? "left" : "right";
	const wide = Math.abs(degrees);
	return wide < 20 ? "straight" : wide < 55 ? `slight ${side}` : wide < 135 ? side : `sharp ${side}`;
}

/** The four winds, as each service names them in French. */
const wind = (degrees) => ["nord", "nord-est", "est", "sud-est", "sud", "sud-ouest", "ouest", "nord-ouest"][Math.round(degrees / 45) % 8];

// ----- Writing -----

const written = [];

/** An answer, as a service sends it: on one line. */
function answer(name, content) {
	const path = join(FOLDER, "answers", `${name}.json`);
	mkdirSync(dirname(path), { recursive: true });
	writeFileSync(path, `${JSON.stringify(content)}\n`);
	written.push(`answers/${name}.json`);
}

function tiles(name, content) {
	const path = join(FOLDER, "tiles", `${name}.mvt`);
	mkdirSync(dirname(path), { recursive: true });
	writeFileSync(path, content);
	written.push(`tiles/${name}.mvt`);
}

// ----- Routes in the town: TomTom, Esri, Valhalla -----

const TOMTOM_MODE = { Drive: "car", Walk: "pedestrian", Cycle: "bicycle" };
const SIDE = { left: "gauche", right: "droite" };

/** TomTom's Routing API, `calculateRoute` with its guidance in French. */
function tomtomRoutes(mode) {
	const ways = waysBetween(START, END, mode).map((edges) => travel(edges, mode)).sort((a, b) => a.seconds - b.seconds);
	const best = ways[0];
	const routes = ways.map((way, n) => {
		// By car the moment's traffic makes it a little longer than the empty road.
		const slow = mode === "Drive" ? [1.09, 1.04, 1.12][n] : 1;
		const seconds = (index) => Math.round(way.clock[index] * slow);
		const total = seconds(way.line.length - 1);
		const meters = Math.round(way.meters);
		const instructions = way.steps.map((s, i) => {
			const p = way.line[s.index];
			const turn = turnName(s.turn);
			const maneuver = i === 0 ? "DEPART" : turn === "straight" ? "STRAIGHT" : `${turn.startsWith("slight") ? "BEAR" : turn.startsWith("sharp") ? "SHARP" : "TURN"}_${turn.split(" ").at(-1).toUpperCase()}`;
			const message = i === 0 ? `Quittez ${s.name}`
				: turn === "straight" ? `Continuez tout droit sur ${s.name}`
				: turn.startsWith("slight") ? `Serrez à ${SIDE[turn.split(" ")[1]]} sur ${s.name}`
				: `Tournez à ${SIDE[turn.split(" ").at(-1)]} sur ${s.name}`;
			return {
				routeOffsetInMeters: Math.round(way.along[s.index]), travelTimeInSeconds: seconds(s.index), point: { latitude: p.lat, longitude: p.lon }, pointIndex: s.index,
				instructionType: i === 0 ? "LOCATION_DEPARTURE" : "TURN", street: s.name, countryCode: "FRA",
				...(i === 0 ? {} : { junctionType: "REGULAR", turnAngleInDecimalDegrees: Math.round(s.turn) }),
				possibleCombineWithNext: false, drivingSide: "RIGHT", maneuver, message,
			};
		});
		const last = way.steps.at(-1);
		const end = way.line.at(-1);
		instructions.push({
			routeOffsetInMeters: meters, travelTimeInSeconds: total, point: { latitude: end.lat, longitude: end.lon }, pointIndex: way.line.length - 1,
			instructionType: "LOCATION_ARRIVAL", street: last.name, countryCode: "FRA", possibleCombineWithNext: false, drivingSide: "RIGHT", maneuver: "ARRIVE_LEFT",
			message: `Vous êtes arrivé à ${last.name}. Votre destination se trouve sur la gauche`,
		});
		// Two maneuvers close to each other are said at once.
		for (let i = 1; i < instructions.length - 1; i++) {
			if (instructions[i + 1].routeOffsetInMeters - instructions[i].routeOffsetInMeters > 110) continue;
			instructions[i].possibleCombineWithNext = true;
			instructions[i].combinedMessage = `${instructions[i].message} puis ${instructions[i + 1].message.replace(/^./, (c) => c.toLowerCase())}`;
		}
		// Groups of instructions: the way out of the first street, the long stretch, the way in.
		const cuts = [0, Math.min(2, instructions.length - 1), instructions.length - 1].filter((c, i, all) => all.indexOf(c) === i);
		const instructionGroups = cuts.slice(0, -1).map((first, i) => {
			const lastIndex = i === cuts.length - 2 ? instructions.length - 1 : cuts[i + 1] - 1;
			const until = instructions[Math.min(lastIndex + 1, instructions.length - 1)];
			const streets = [...new Set(instructions.slice(first, lastIndex + 1).map((x) => x.street))];
			return {
				firstInstructionIndex: first, lastInstructionIndex: lastIndex, groupLengthInMeters: until.routeOffsetInMeters - instructions[first].routeOffsetInMeters,
				groupMessage: i === 0 ? `Quittez ${streets[0]}${streets[1] ? ` et continuez vers ${streets[1]}` : ""}` : `Prenez ${streets.slice(0, 2).join(", puis ")}. Vous arrivez à ${last.name}`,
			};
		});
		const summary = {
			lengthInMeters: meters, travelTimeInSeconds: total, trafficDelayInSeconds: mode === "Drive" ? [38, 0, 61][n] : 0, trafficLengthInMeters: mode === "Drive" ? [240, 0, 410][n] : 0,
			departureTime: paris(NOW), arrivalTime: paris(NOW + total * 1000),
		};
		if (mode === "Drive") Object.assign(summary, {
			noTrafficTravelTimeInSeconds: Math.round(way.seconds), historicTrafficTravelTimeInSeconds: Math.round(way.seconds * 1.05), liveTrafficIncidentsTravelTimeInSeconds: total,
		});
		if (n > 0) {
			// Where it leaves the first way.
			let apart = 0;
			while (apart < way.line.length - 1 && apart < best.line.length - 1 && way.line[apart + 1].lat === best.line[apart + 1].lat && way.line[apart + 1].lon === best.line[apart + 1].lon) apart++;
			Object.assign(summary, { deviationDistance: Math.round(way.along[apart]), deviationTime: seconds(apart), deviationPoint: { latitude: way.line[apart].lat, longitude: way.line[apart].lon } });
		}
		const route = { summary, legs: [{ summary: { ...summary }, points: way.line.map((p) => ({ latitude: p.lat, longitude: p.lon })) }] };
		for (const key of ["deviationDistance", "deviationTime", "deviationPoint"]) delete route.legs[0].summary[key];
		if (mode !== "Drive") route.sections = [{ startPointIndex: 0, endPointIndex: way.line.length - 1, sectionType: "TRAVEL_MODE", travelMode: TOMTOM_MODE[mode] }];
		route.guidance = { instructions, instructionGroups };
		return route;
	});
	return { formatVersion: "0.0.12", routes };
}

for (const [name, mode] of [["tomtom_drive", "Drive"], ["tomtom_walk", "Walk"], ["tomtom_cycle", "Cycle"]]) answer(name, tomtomRoutes(mode));

/** Esri's World Route service, `solve` with its directions in French. Its stops are named by who asks. */
function esriRoute(mode) {
	const way = travel(wayBetween(START, END, mode), mode);
	const minutes = (seconds) => round(seconds / 60, 4);
	const name = "votre départ - votre destination";
	const start = NOW;
	const end = NOW + Math.round(way.seconds) * 1000;
	const xy = (p) => [p.lon, p.lat];
	const directions = [{ length: 0, time: 0, text: "Démarrer à votre départ", maneuverType: "esriDMTDepart", index: 0, end: 0, strings: [{ string: "votre départ", stringType: "esriDSTGeneral" }] }];
	way.steps.forEach((s, i) => {
		const turn = turnName(s.turn);
		const next = way.steps[i + 1];
		const text = i === 0 ? `Aller vers ${wind(s.after).replace(/^(est|ouest)$/, "l'$1").replace(/^(nord|sud)/, "le $1")} sur ${s.name}${next ? ` vers ${next.name}` : ""}`
			: turn === "straight" ? `Continuer sur ${s.name}`
			: turn.startsWith("slight") ? `Tourner légèrement à ${SIDE[turn.split(" ")[1]]} sur ${s.name}`
			: `Tourner à ${SIDE[turn.split(" ").at(-1)]} sur ${s.name}`;
		const type = i === 0 || turn === "straight" ? "esriDMTStraight" : `esriDMT${turn.startsWith("slight") ? "Bear" : turn.startsWith("sharp") ? "Sharp" : "Turn"}${turn.endsWith("left") ? "Left" : "Right"}`;
		directions.push({ length: round(s.meters / 1000, 4), time: minutes(s.seconds), text, maneuverType: type, index: s.index, end: s.end, strings: [{ string: s.name, stringType: "esriDSTStreetName" }] });
	});
	const last = way.line.length - 1;
	directions.push({ length: 0, time: 0, text: "Arriver à votre destination, sur la gauche", maneuverType: "esriDMTStop", index: last, end: last, strings: [{ string: "votre destination", stringType: "esriDSTGeneral" }] });
	const total = mode === "Walk" ? "Total_WalkTime" : "Total_TravelTime";
	const kilometers = round(directions.reduce((sum, d) => sum + d.length, 0), 4);
	const lats = way.line.map((p) => p.lat);
	const lons = way.line.map((p) => p.lon);
	const fields = [
		["ObjectID", "esriFieldTypeOID"], ["Name", "esriFieldTypeString", 1024], ["FirstStopID", "esriFieldTypeInteger"], ["LastStopID", "esriFieldTypeInteger"], ["StopCount", "esriFieldTypeInteger"],
		["StartTime", "esriFieldTypeDate", 8], ["EndTime", "esriFieldTypeDate", 8], ["StartTimeUTC", "esriFieldTypeDate", 8], ["EndTimeUTC", "esriFieldTypeDate", 8],
		[total, "esriFieldTypeDouble"], ["Total_Miles", "esriFieldTypeDouble"], ["Total_Kilometers", "esriFieldTypeDouble"], ["Shape_Length", "esriFieldTypeDouble"],
	];
	return {
		messages: mode === "Drive" ? [{ type: 50, description: "Les heures de départ et d'arrivée tiennent compte de la circulation au moment de la demande." }] : [],
		checksum: token(`esri ${mode}`, 11, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz") + "=",
		requestID: [8, 4, 4, 4, 12].map((n, i) => token(`esri request ${mode} ${i}`, n)).join("-"),
		routes: {
			fieldAliases: Object.fromEntries(fields.map(([f]) => [f, f])),
			geometryType: "esriGeometryPolyline",
			spatialReference: { wkid: 4326, latestWkid: 4326 },
			fields: fields.map(([f, type, length]) => ({ name: f, type, alias: f, ...(length ? { length } : {}) })),
			features: [{
				attributes: {
					ObjectID: 1, Name: name, FirstStopID: 1, LastStopID: 2, StopCount: 2, StartTime: start + 3_600_000, EndTime: end + 3_600_000, StartTimeUTC: start, EndTimeUTC: end,
					[total]: minutes(way.seconds), Total_Miles: round(kilometers / 1.609344, 4), Total_Kilometers: kilometers, Shape_Length: round(way.line.slice(1).reduce((sum, p, i) => sum + Math.hypot(p.lon - way.line[i].lon, p.lat - way.line[i].lat), 0), 4),
				},
				geometry: { paths: [way.line.map(xy)] },
			}],
		},
		directions: [{
			routeId: 1, routeName: name,
			summary: {
				totalLength: kilometers, totalTime: minutes(way.seconds), totalDriveTime: minutes(way.seconds),
				envelope: { xmin: Math.min(...lons), ymin: Math.min(...lats), xmax: Math.max(...lons), ymax: Math.max(...lats), spatialReference: { wkid: 4326, latestWkid: 4326 } },
			},
			features: directions.map((d) => ({
				attributes: { length: d.length, time: d.time, text: d.text, ETA: start + Math.round(way.clock[d.index]) * 1000 + 3_600_000, arriveTimeUTC: start + Math.round(way.clock[d.index]) * 1000, maneuverType: d.maneuverType },
				compressedGeometry: compressed(way.line.slice(d.index, d.end + 1)),
				strings: d.strings,
			})),
		}],
	};
}

answer("esri_walk", esriRoute("Walk"));
answer("esri_drive", esriRoute("Drive"));

/** Valhalla's `route`, by bike on the quiet streets, in French. */
function valhallaRoute() {
	const way = travel(wayBetween(START, END, "Quiet"), "Quiet", 6);
	const kilometers = (meters) => round(meters / 1000, 3);
	const verbal = (text) => text.replace(/\.$/, "");
	const maneuvers = way.steps.map((s, i) => {
		const turn = turnName(s.turn);
		const type = i === 0 ? 2 : { straight: 8, "slight right": 9, right: 10, "sharp right": 11, "sharp left": 14, left: 15, "slight left": 16 }[turn];
		const instruction = i === 0 ? `Roulez à vélo vers ${wind(s.after).replace(/^(est|ouest)$/, "l'$1").replace(/^(nord|sud)/, "le $1")} sur ${s.name}.`
			: turn === "straight" ? `Continuez sur ${s.name}.`
			: turn.startsWith("slight") ? `Serrez à ${SIDE[turn.split(" ")[1]]} sur ${s.name}.`
			: `Tournez à ${SIDE[turn.split(" ").at(-1)]} sur ${s.name}.`;
		const m = { type, instruction };
		if (i > 0) m.verbal_transition_alert_instruction = verbal(instruction);
		m.verbal_succinct_transition_instruction = verbal(instruction.replace(/ sur .*$/, "."));
		m.verbal_pre_transition_instruction = instruction;
		m.verbal_post_transition_instruction = `Continuez pendant ${Math.round(s.meters / 10) * 10} mètres.`;
		m.street_names = [s.name];
		if (i > 0) m.bearing_before = Math.round(s.before);
		Object.assign(m, { bearing_after: Math.round(s.after), time: round(s.seconds, 3), length: kilometers(s.meters), cost: round(s.seconds * 1.4, 3), begin_shape_index: s.index, end_shape_index: s.end });
		if (s.kind === "walk") m.rough = false;
		if (s.meters < 90) m.verbal_multi_cue = true;
		return Object.assign(m, { travel_mode: "bicycle", travel_type: "hybrid" });
	});
	const last = way.line.length - 1;
	maneuvers.push({
		type: 5, instruction: "Votre destination est à droite.", verbal_transition_alert_instruction: "Votre destination sera à droite", verbal_pre_transition_instruction: "Votre destination est à droite",
		bearing_before: Math.round(way.steps.at(-1).after), time: 0, length: 0, cost: 0, begin_shape_index: last, end_shape_index: last, travel_mode: "bicycle", travel_type: "hybrid",
	});
	const lats = way.line.map((p) => p.lat);
	const lons = way.line.map((p) => p.lon);
	const summary = {
		has_time_restrictions: false, has_toll: false, has_highway: false, has_ferry: false, min_lat: round(Math.min(...lats), 5), min_lon: round(Math.min(...lons), 5), max_lat: round(Math.max(...lats), 5), max_lon: round(Math.max(...lons), 5),
		time: round(way.seconds, 3), length: round(maneuvers.reduce((sum, m) => sum + m.length, 0), 3), cost: round(way.seconds * 1.4, 3),
	};
	const stop = (p, i) => ({ type: "break", lat: p.lat, lon: p.lon, side_of_street: i === 0 ? "left" : "right", original_index: i });
	return {
		trip: {
			locations: [stop(rounded(spot(...START), 5), 0), stop(rounded(spot(...END), 5), 1)],
			legs: [{ maneuvers, summary: { level_changes: [], ...summary }, shape: polyline(way.line, 6) }],
			summary, status_message: "Found route between points", status: 0, units: "kilometers", language: "fr-FR",
		},
	};
}

answer("valhalla_bike", valhallaRoute());

// ----- Public transport: the network -----

const AGENCY = { id: "AST:Operator:ASTROLABE", name: "Astrolabe", url: "https://astrolabe.example.org" };
/** The network as its operator publishes it, and as the region does: the same runs under other numbers. */
const FEED = "fr-astrolabe-sainte-lune";
const REGION_FEED = "fr-pays-de-selene-mobilites";

/**
 * The lines: their stops on the plan, the seconds between two departures, when the first one of an hour leaves and
 * their pace in meters a second. The tram has a colour and no colour for its text, bus 12 has both, bus 5 neither.
 */
const LINES = [
	{
		name: "T1", mode: "TRAM", type: 0, color: "5B3FA0", long: "Port des Syzygies - Observatoire", every: 480, first: 60, pace: 6.2,
		stops: [["Port des Syzygies", -55, -380], ["Marées", -55, -210], ["Éclipses", -55, 0], ["Équinoxes", -55, 240], ["Perséides", -55, 480], ["Trois-Comètes", -55, 742], ["Voie Lactée", -55, 960], ["Noctiluques", -55, 1166], ["Observatoire", -55, 1400]],
	},
	{
		name: "12", mode: "BUS", type: 3, color: "E2A400", text: "1A1A1A", long: "Capitainerie - Gare de Sainte-Lune", every: 720, first: 480, pace: 4.9,
		stops: [["Capitainerie", -430, -380], ["Gnomon", -250, -380], ["Port des Syzygies", -55, -380], ["Grande-Ourse", 250, -380], ["Zénith", 420, -380], ["Apogée", 420, -30], ["Solstice", 420, 240], ["Aurore", 420, 480], ["Halle aux Comètes", 420, 742], ["Planétarium", 420, 960], ["Gare de Sainte-Lune", 420, 1166]],
	},
	{
		name: "5", mode: "BUS", type: 3, long: "Nadir - Solstice", every: 900, first: 240, pace: 4.4,
		stops: [["Nadir", -430, 240], ["Lavoir", -250, 240], ["Équinoxes", -55, 240], ["Halo", 250, 240], ["Solstice", 420, 240]],
	},
];

/** The stops, each once: those of two lines are one place. */
const STOPS = new Map();
for (const line of LINES) {
	for (const [name, x, y] of line.stops) {
		if (!STOPS.has(name)) STOPS.set(name, { name, plan: [x, y], at: rounded(spot(x, y), 5), number: 1000 + STOPS.size * 7, code: name.normalize("NFD").replace(/[^A-Za-z]/g, "").toUpperCase().slice(0, 4), modes: [] });
		if (!STOPS.get(name).modes.includes(line.mode)) STOPS.get(name).modes.push(line.mode);
	}
}
const lineOf = (name) => LINES.find((l) => l.name === name);

/** A moment as MOTIS writes it. */
const utc = (ms) => new Date(ms).toISOString().slice(0, 19) + "Z";

/** The stops of a line one way or the other, with the seconds from its first stop: a vehicle waits 20 s at each. */
function timetable(line, direction) {
	const stops = direction === 0 ? line.stops : [...line.stops].reverse();
	let clock = 0;
	return stops.map(([name, x, y], i) => {
		if (i > 0) clock += Math.ceil(Math.hypot(x - stops[i - 1][1], y - stops[i - 1][2]) / line.pace / 10) * 10;
		const arrival = clock;
		if (i > 0 && i < stops.length - 1) clock += 20;
		return { stop: STOPS.get(name), arrival, departure: clock };
	});
}

/** The runs of a line one way that are on the road between two moments: each with the moment it leaves its first stop. */
function runs(line, direction, from, until) {
	const table = timetable(line, direction);
	const out = [];
	const hour = Math.floor(from / 3_600_000) * 3_600_000 - 3_600_000;
	for (let start = hour + (line.first + (direction === 1 ? line.every / 2 : 0)) * 1000; start <= until; start += line.every * 1000) {
		if (start + table.at(-1).arrival * 1000 >= from) out.push({ line, direction, start, table, number: Math.round((start - hour) / 1000 / line.every) });
	}
	return out;
}

/** The way of a line between two of its stops, as points. */
function track(table, from, to, digits = 5) {
	const out = [];
	for (let i = from; i < to; i++) {
		const points = drawn(table[i].stop.plan, table[i + 1].stop.plan).map((p) => rounded(at(...bent(p)), digits));
		if (out.length > 0) points.shift();
		out.push(...points);
	}
	return out;
}

/**
 * A trip from the quay to the street of the shops with one line: the walk to a stop, the first run that leaves after
 * one is there (or the one after it), the ride, and the walk from the stop where one gets off.
 */
function journey(lineName, board, alight, skip = 0) {
	const line = lineOf(lineName);
	const direction = line.stops.findIndex((s) => s[0] === board) < line.stops.findIndex((s) => s[0] === alight) ? 0 : 1;
	const table = timetable(line, direction);
	const [a, b] = [table.findIndex((t) => t.stop.name === board), table.findIndex((t) => t.stop.name === alight)];
	const walkIn = travel(wayBetween(START, table[a].stop.plan, "Walk"), "Walk", 6);
	const walkOut = travel(wayBetween(table[b].stop.plan, END, "Walk"), "Walk", 6);
	const ready = NOW + (Math.round(walkIn.seconds) + 60) * 1000;
	const run = runs(line, direction, NOW, NOW + 7_200_000).filter((r) => r.start + table[a].departure * 1000 >= ready)[skip];
	const boardAt = run.start + table[a].departure * 1000;
	const alightAt = run.start + table[b].arrival * 1000;
	return {
		line, direction, table, run, a, b, walkIn, walkOut, boardAt, alightAt, headsign: table.at(-1).stop.name,
		leave: boardAt - (Math.round(walkIn.seconds) + 60) * 1000, arrive: alightAt + Math.round(walkOut.seconds) * 1000,
		ride: track(table, a, b, 6), meters: lengthOf(track(table, a, b, 6)),
	};
}

const JOURNEYS = [journey("T1", "Port des Syzygies", "Trois-Comètes"), journey("12", "Gnomon", "Halle aux Comètes"), journey("T1", "Port des Syzygies", "Trois-Comètes", 1)].sort((x, y) => x.arrive - y.arrive);

// ----- Public transport with HERE -----

/** HERE's Public Transit API, `routes` with its polylines, intermediate stops and travel summaries. */
function hereTransit() {
	const station = (stop, line) => ({ name: stop.name, type: "station", location: { lat: stop.at.lat, lng: stop.at.lon }, id: `${token(`here station ${stop.name}`, 5, "0123456789")}_${stop.number}`, code: stop.code, wheelchairAccessible: line.mode === "TRAM" ? "yes" : "unknown" });
	const place = (p) => ({ type: "place", location: { lat: round(p.lat, 5), lng: round(p.lon, 5) } });
	const routes = JOURNEYS.map((j, n) => {
		const walk = (id, way, from, to, departure) => ({
			id, type: "pedestrian",
			departure: { time: paris(departure), place: from }, arrival: { time: paris(departure + Math.round(way.seconds) * 1000), place: to },
			travelSummary: { duration: Math.round(way.seconds), length: Math.round(way.meters) },
			polyline: flexible(way.line, 6), transport: { mode: "pedestrian" },
		});
		const transit = {
			id: `R${n}-S1`, type: "transit",
			departure: { time: paris(j.boardAt), place: station(j.table[j.a].stop, j.line) }, arrival: { time: paris(j.alightAt), place: station(j.table[j.b].stop, j.line) },
			intermediateStops: j.table.slice(j.a + 1, j.b).map((t) => ({ departure: { time: paris(j.run.start + t.departure * 1000), place: station(t.stop, j.line) }, duration: 20 })),
			travelSummary: { duration: (j.alightAt - j.boardAt) / 1000, length: Math.round(j.meters) },
			polyline: flexible(j.ride, 7),
			transport: {
				mode: j.line.mode === "TRAM" ? "lightRail" : "bus", name: j.line.name, category: j.line.mode === "TRAM" ? "Tram" : "Bus", color: `#${j.line.color}`, textColor: `#${j.line.text ?? "FFFFFF"}`,
				headsign: j.headsign, shortName: j.line.name, longName: j.line.long,
			},
			agency: { id: token("here agency", 8), name: AGENCY.name, website: AGENCY.url },
		};
		return {
			id: `R${n}`,
			sections: [
				walk(`R${n}-S0`, j.walkIn, place(j.walkIn.line[0]), station(j.table[j.a].stop, j.line), j.boardAt - (Math.round(j.walkIn.seconds) + 60) * 1000),
				transit,
				walk(`R${n}-S2`, j.walkOut, station(j.table[j.b].stop, j.line), place(j.walkOut.line.at(-1)), j.alightAt),
			],
		};
	});
	return { routes };
}

answer("here_transit", hereTransit());

// ----- Public transport with Transitous (MOTIS) -----

const stopId = (stop) => `${FEED}_AST:Quay:${stop.number}`;
const tripId = (run) => `${new Date(run.start).toISOString().slice(0, 10).replaceAll("-", "")}_${new Date(run.start + 3_600_000).toISOString().slice(11, 16)}_${FEED}_AST:ServiceJourney:${run.line.name}-${run.direction}-${run.number}`;

/** A stop as MOTIS gives it; with [times], as a run passes it. */
function motisStop(stop, times = {}) {
	const out = { name: stop.name, stopId: stopId(stop), parentId: `${FEED}_AST:StopPlace:${stop.number - 1}`, importance: round(0.02 + stop.modes.length * 0.011 + (stop.number % 5) / 400, 4), lat: stop.at.lat, lon: stop.at.lon, tz: "Europe/Paris", stopCode: stop.code };
	for (const key of ["arrival", "departure"]) {
		if (times[key] === undefined) continue;
		out[key] = utc(times[key] + (times.late ?? 0) * 1000);
		out[`scheduled${key[0].toUpperCase()}${key.slice(1)}`] = utc(times[key]);
		out[`${key}TimestampReason`] = times.real ? "PREDICTED" : "NO_RT_DATA";
	}
	return Object.assign(out, { vertexType: "TRANSIT", pickupType: "NORMAL", dropoffType: "NORMAL", cancelled: false, modes: stop.modes });
}

/** What MOTIS says of a line wherever it speaks of one of its runs. */
function motisLine(run, real) {
	const { line } = run;
	const out = { mode: line.mode, realTime: real, scheduled: true, headsign: run.table.at(-1).stop.name };
	if (line.color) out.routeColor = line.color;
	if (line.text) out.routeTextColor = line.text;
	return Object.assign(out, {
		routeType: line.type, routeId: `${FEED}_AST:Line:${line.name}`, directionId: String(run.direction), agencyName: AGENCY.name, agencyUrl: AGENCY.url, agencyId: AGENCY.id,
		tripId: tripId(run), routeShortName: line.name, routeLongName: line.long, tripShortName: "", displayName: line.name, cancelled: false,
		source: `${FEED.replace("-", "_")}.gtfs.zip/stop_times.txt:${4100 + run.number * 18}:${4100 + run.number * 18 + run.table.length - 1}`,
	});
}

function motisPlan() {
	const pin = (name, p) => ({ name, lat: round(p.lat, 5), lon: round(p.lon, 5), level: 0, vertexType: "NORMAL" });
	const geometry = (line) => ({ points: polyline(line, 6), precision: 6, length: line.length });
	const walk = (way, from, to, departure) => {
		const arrival = departure + Math.round(way.seconds) * 1000;
		return {
			mode: "WALK", from: { ...from, departure: utc(departure), scheduledDeparture: utc(departure) }, to: { ...to, arrival: utc(arrival), scheduledArrival: utc(arrival) },
			duration: Math.round(way.seconds), startTime: utc(departure), endTime: utc(arrival), scheduledStartTime: utc(departure), scheduledEndTime: utc(arrival), realTime: false, scheduled: true,
			distance: round(way.meters, 1), legGeometry: geometry(way.line),
			steps: way.steps.map((s, i) => ({
				relativeDirection: i === 0 ? "DEPART" : { straight: "CONTINUE", "slight left": "SLIGHTLY_LEFT", "slight right": "SLIGHTLY_RIGHT", left: "LEFT", right: "RIGHT", "sharp left": "HARD_LEFT", "sharp right": "HARD_RIGHT" }[turnName(s.turn)],
				distance: round(s.meters, 1), fromLevel: 0, toLevel: 0, polyline: geometry(way.line.slice(s.index, s.end + 1)), streetName: s.name, exit: "", stayOn: false, area: s.kind === "walk", toll: false,
			})),
		};
	};
	const itineraries = JOURNEYS.map((j) => {
		const real = j.line.mode === "TRAM";
		const visit = (i, keys) => motisStop(j.table[i].stop, { ...Object.fromEntries(keys.map((k) => [k, j.run.start + j.table[i][k] * 1000])), real });
		const ride = {
			mode: j.line.mode, from: visit(j.a, j.a === 0 ? ["departure"] : ["arrival", "departure"]), to: visit(j.b, ["arrival"]),
			duration: (j.alightAt - j.boardAt) / 1000, startTime: utc(j.boardAt), endTime: utc(j.alightAt), scheduledStartTime: utc(j.boardAt), scheduledEndTime: utc(j.alightAt),
			...motisLine(j.run, real),
			tripFrom: visit(0, ["departure"]), tripTo: visit(j.table.length - 1, ["arrival"]),
			intermediateStops: j.table.slice(j.a + 1, j.b).map((_, i) => visit(j.a + 1 + i, ["arrival", "departure"])),
			legGeometry: geometry(j.ride), distance: round(j.meters, 1), interlineWithPreviousLeg: false, bikesAllowed: j.line.mode === "TRAM", wheelchairAccessible: j.line.mode === "TRAM" ? "ACCESSIBLE" : "NO_INFORMATION", reservation: "NONE", alternatives: [],
		};
		// Its realTime comes before the name of its line in what MOTIS writes; the order changes nothing.
		const legs = [
			walk(j.walkIn, pin("START", j.walkIn.line[0]), motisStop(j.table[j.a].stop), j.leave),
			ride,
			walk(j.walkOut, motisStop(j.table[j.b].stop), pin("END", j.walkOut.line.at(-1)), j.alightAt),
		];
		return { duration: (j.arrive - j.leave) / 1000, startTime: utc(j.leave), endTime: utc(j.arrive), transfers: 0, id: token(`itinerary ${j.line.name} ${j.run.start}`, 16), legs };
	});
	const from = rounded(spot(...START), 5);
	const to = rounded(spot(...END), 5);
	return {
		debugOutput: { direct: 2, execute_time: 14, fastest_direct: 22, interval_extensions: 1, n_routing_time: 9, n_routes_visited: 41, n_footpaths_visited: 187, n_earliest_trip_calls: 96, prepare: 3 },
		from: { name: "START", lat: from.lat, lon: from.lon, level: 0, vertexType: "NORMAL" }, to: { name: "END", lat: to.lat, lon: to.lon, level: 0, vertexType: "NORMAL" },
		direct: [], itineraries,
		previousPageCursor: `EARLIER|${Math.round(NOW / 1000) - 60}`, nextPageCursor: `LATER|${Math.round(NOW / 1000) + 3_660}`,
	};
}

answer("transit_plan", motisPlan());

/** A message of the network, as MOTIS hands on what a feed says (GTFS-realtime service alerts). */
const MOVED_STOP = {
	headerText: "Arrêt Éclipses déplacé",
	descriptionText: "<p>En raison de travaux sur la place des Éclipses, l'arrêt Éclipses en direction d'Observatoire est reporté de 60 mètres, devant le numéro 3 de la rue des Sélénites.</p>",
	effect: "STOP_MOVED", cause: "CONSTRUCTION",
	communicationPeriod: [{ start: "2026-12-10T05:00:00Z" }], impactPeriod: [{ start: "2026-12-14T03:00:00Z", end: "2026-12-23T23:00:00Z" }],
	url: "https://astrolabe.example.org/infos-trafic/eclipses",
};

/** MOTIS's `stoptimes` around the church: the next departures of the stops within a few hundred meters. */
function motisDepartures() {
	const from = NOW - 120_000;
	const until = NOW + 39 * 60_000;
	const stopTimes = [];
	const passing = (lineName, stopName, most) => {
		for (const direction of [0, 1]) {
			const line = lineOf(lineName);
			const table = timetable(line, direction);
			const i = table.findIndex((t) => t.stop.name === stopName);
			const found = runs(line, direction, from - 3_600_000, until).filter((r) => r.start + table[i].departure * 1000 >= from && r.start + table[i].departure * 1000 <= until).slice(0, most);
			for (const run of found) stopTimes.push({ run, i, table, last: i === table.length - 1 });
		}
	};
	passing("T1", "Éclipses", 5);
	passing("5", "Équinoxes", 3);
	passing("12", "Port des Syzygies", 2);
	// A tram that ends at the quay is announced there too, and has no departure.
	passing("T1", "Port des Syzygies", 1);
	const out = [];
	for (const { run, i, table, last } of stopTimes) {
		const tram = run.line.mode === "TRAM";
		// The tram tells where it is: the first one is a little late, and already gone. Buses only have their timetable.
		const late = tram ? [40, 0, 70, 0, 20][run.number % 5] : 0;
		const times = { real: tram, late };
		if (i > 0) times.arrival = run.start + table[i].arrival * 1000;
		if (!last) times.departure = run.start + table[i].departure * 1000;
		const place = motisStop(table[i].stop, times);
		if (tram && run.direction === 0 && table[i].stop.name === "Éclipses") place.alerts = [MOVED_STOP];
		const visit = (index, key) => motisStop(table[index].stop, { [key]: run.start + table[index][key] * 1000, real: tram });
		const cancelled = run.line.name === "5" && run.direction === 1 && run.number % 4 === 1;
		out.push({ place: { ...place, cancelled }, ...motisLine(run, tram), cancelled, tripCancelled: cancelled, pickupDropoffType: "NORMAL", tripFrom: visit(0, "departure"), tripTo: visit(table.length - 1, "arrival"), bikesAllowed: tram, wheelchairAccessible: tram ? "ACCESSIBLE" : "NO_INFORMATION", reservation: "NONE" });
		if (!tram || last) continue;
		// The same run as the region publishes it: its own numbers, capitals, the timetable only.
		const number = 52_000 + run.number * 9 + run.direction;
		const again = (stop, key, moment) => ({
			name: stop.name.normalize("NFD").replace(/[\u0300-\u036f]/g, "").toUpperCase(), stopId: `${REGION_FEED}_${stop.number * 3}`, parentId: `${REGION_FEED}_SL${stop.number}`, importance: round(0.02 + stop.modes.length * 0.011, 4),
			lat: round(stop.at.lat + 0.00002, 5), lon: stop.at.lon, tz: "Europe/Paris", stopCode: `SL${stop.number}`,
			...Object.fromEntries(key.flatMap((k, n) => [[k, utc(moment[n])], [`scheduled${k[0].toUpperCase()}${k.slice(1)}`, utc(moment[n])], [`${k}TimestampReason`, "NO_RT_DATA"]])),
			vertexType: "TRANSIT", pickupType: "NORMAL", dropoffType: "NORMAL", cancelled: false, modes: ["TRAM"],
		});
		const moments = [run.start + table[i].arrival * 1000, run.start + table[i].departure * 1000];
		out.push({
			place: again(table[i].stop, i > 0 ? ["arrival", "departure"] : ["departure"], i > 0 ? moments : [moments[1]]),
			mode: "TRAM", realTime: false, scheduled: true, headsign: table.at(-1).stop.name.toUpperCase(), routeColor: run.line.color, routeTextColor: "FFFFFF", routeType: 0,
			routeId: `${REGION_FEED}_T1`, directionId: String(run.direction), agencyName: AGENCY.name, agencyUrl: "https://mobilites.pays-de-selene.example.org", agencyId: "7",
			tripId: `${new Date(run.start).toISOString().slice(0, 10).replaceAll("-", "")}_${new Date(run.start + 3_600_000).toISOString().slice(11, 16)}_${REGION_FEED}_${number}`,
			routeShortName: "T1", routeLongName: "PORT DES SYZYGIES - OBSERVATOIRE", tripShortName: "", displayName: "T1", cancelled: false, tripCancelled: false, pickupDropoffType: "NORMAL",
			source: `${REGION_FEED.replaceAll("-", "_")}.gtfs.zip/stop_times.txt:${number}:${number + 8}`,
			tripFrom: again(table[0].stop, ["departure"], [run.start]), tripTo: again(table.at(-1).stop, ["arrival"], [run.start + table.at(-1).arrival * 1000]),
			bikesAllowed: false, wheelchairAccessible: "NO_INFORMATION", reservation: "NONE",
		});
	}
	const when = (t) => Date.parse(t.place.departure ?? t.place.arrival);
	out.sort((a, b) => when(a) - when(b));
	return {
		stopTimes: out, place: { name: "46.11799,-0.42984", lat: MIDDLE.lat, lon: MIDDLE.lon, level: 0, vertexType: "NORMAL" },
		previousPageCursor: `EARLIER|${Math.round(from / 1000)}`, nextPageCursor: `LATER|${Math.round(until / 1000)}`,
	};
}

answer("transit_departures", motisDepartures());

/** The area the vehicles are asked in: the town, with a margin. */
const AREA = { south: 46.112, west: -0.438, north: 46.132, east: -0.422 };

/**
 * MOTIS's `map/trips`: the vehicles on the road in the ten minutes to come, as the bits of their runs between two
 * stops. Two coaches go through the town between two stops far from it: a line across the map, with no point in it.
 */
function motisVehicles() {
	const from = NOW - 30_000;
	const until = NOW + 600_000;
	const out = [];
	const bare = (stop) => {
		const { name, stopId: id, parentId, importance, lat, lon, tz, stopCode, modes } = motisStop(stop);
		return { name, stopId: id, parentId, importance, lat, lon, tz, stopCode, vertexType: "TRANSIT", modes };
	};
	for (const line of LINES) {
		for (const direction of [0, 1]) {
			for (const run of runs(line, direction, from, until)) {
				const tram = line.mode === "TRAM";
				const late = tram ? [40, 0, 70, 0, 20][run.number % 5] * 1000 : 0;
				run.table.slice(0, -1).forEach((t, i) => {
					const departure = run.start + t.departure * 1000;
					const arrival = run.start + run.table[i + 1].arrival * 1000;
					if (arrival + late < from || departure + late > until) return;
					const path = track(run.table, i, i + 1);
					const segment = { trips: [{ tripId: tripId(run), routeShortName: line.name, displayName: line.name }] };
					if (line.color) segment.routeColor = line.color;
					if (line.text) segment.routeTextColor = line.text;
					out.push(Object.assign(segment, {
						mode: line.mode, distance: round(lengthOf(path), 1), from: bare(t.stop), to: bare(run.table[i + 1].stop),
						departure: utc(departure + late), arrival: utc(arrival + late), scheduledDeparture: utc(departure), scheduledArrival: utc(arrival), realTime: tram, polyline: polyline(path, 5),
					}));
				});
			}
		}
	}
	const far = (name, x, y, number) => ({ name, stopId: `fr-cars-haute-rive_${number}`, importance: 0.0164, lat: round(at(x, y).lat, 5), lon: round(at(x, y).lon, 5), tz: "Europe/Paris", vertexType: "TRANSIT", modes: ["COACH"] });
	const coach = (a, b, departure, minutes, number) => ({
		trips: [{ tripId: `20261217_${new Date(departure + 3_600_000).toISOString().slice(11, 16)}_fr-cars-haute-rive_${number}`, routeShortName: "301", displayName: "301" }],
		mode: "COACH", distance: round(quick(at(a[1], a[2]), at(b[1], b[2])), 1), from: far(...a), to: far(...b),
		departure: utc(departure), arrival: utc(departure + minutes * 60_000), scheduledDeparture: utc(departure), scheduledArrival: utc(departure + minutes * 60_000), realTime: false,
		polyline: polyline([at(a[1], a[2]), at(b[1], b[2])], 5),
	});
	const west = ["Les Quatre-Vents", -9_400, -1_900, 4_410];
	const east = ["Bois-Chantant", 8_700, 2_300, 4_418];
	out.push(coach(west, east, NOW - 8 * 60_000, 21, 301_014), coach(east, west, NOW - 5 * 60_000, 21, 301_015));
	out.sort((a, b) => Date.parse(a.departure) - Date.parse(b.departure));
	return out;
}

answer("transit_vehicles", motisVehicles());

// ----- What can be hired: Transitous again (MOTIS's `rentals`, from the operators' GBFS feeds) -----

const uuid = (text) => [8, 4, 4, 4, 12].map((n, i) => token(`${text} ${i}`, n)).join("-");

function motisRentals() {
	const next = dice(96_100);
	const near = (x, y, most) => {
		const [angle, far] = [next() * 2 * Math.PI, next() * most];
		return rounded(spot(x + Math.cos(angle) * far, y + Math.sin(angle) * far), 5);
	};
	const box = (points) => [[Math.min(...points.map((p) => p.lon)), Math.min(...points.map((p) => p.lat))], [Math.max(...points.map((p) => p.lon)), Math.max(...points.map((p) => p.lat))]];
	const stations = [];
	const vehicles = [];
	const type = (id, name, formFactor, propulsionType, returnConstraint) => ({ id, name, formFactor, propulsionType, returnConstraint, returnConstraintGuessed: false });
	const provider = (id, group, name, url, vehicleTypes, purchaseUrl = "") => ({
		id, name, groupId: group, operator: name, url, purchaseUrl, vehicleTypes, formFactors: [...new Set(vehicleTypes.map((t) => t.formFactor))],
		defaultRestrictions: { vehicleTypeIdxs: [], rideStartAllowed: true, rideEndAllowed: true, rideThroughAllowed: true }, globalGeofencingRules: [],
	});
	const station = (providerId, group, id, name, p, counts, more = {}) => {
		const formFactors = more.formFactors ?? ["BICYCLE"];
		stations.push({
			providerId, providerGroupId: group, id, name, lat: p.lat, lon: p.lon, ...(more.address ? { address: more.address } : {}), rentalUriAndroid: "", rentalUriIOS: "", rentalUriWeb: "",
			isRenting: true, isReturning: true, numVehiclesAvailable: more.figure ?? Object.values(counts).reduce((a, b) => a + b, 0), formFactors,
			vehicleTypesAvailable: counts, vehicleDocksAvailable: more.docks === undefined ? {} : { [Object.keys(counts)[0] ?? "classic"]: more.docks }, bbox: box([p]),
		});
	};
	const vehicle = (providerId, group, text, typeId, formFactor, propulsionType, p, more = {}) => {
		const id = uuid(text);
		vehicles.push({
			providerId, providerGroupId: group, id, typeId, lat: p.lat, lon: p.lon, formFactor, propulsionType, returnConstraint: more.stationId ? "ANY_STATION" : "NONE", stationId: more.stationId ?? "",
			isReserved: more.reserved ?? false, isDisabled: more.disabled ?? false, rentalUriAndroid: more.link ? `${more.link}${id}?platform=android` : "", rentalUriIOS: more.link ? `${more.link}${id}?platform=ios` : "", rentalUriWeb: "",
		});
	};

	// The town's bikes: stations that count what they hold, by sort. The feed writes their names without accents.
	const velune = "fr-velune-sainte-lune";
	[
		["Place des Eclipses", 10, 40, { electric: 5 }, 7], ["Grande-Ourse", 250, 20, { classic: 1, electric: 1 }, 10], ["Port des Syzygies", -40, -370, { classic: 0, electric: 0 }, 12],
		["Gnomon", -250, -200, { classic: 3 }, 5], ["Equinoxes", -70, 250, { classic: 4, electric: 2 }, 6], ["Perigee", -250, -40, { classic: 2 }, 8], ["Rue de l'Apogee", 160, -40, { classic: 6, electric: 1 }, 1],
		["Marees", 60, -215, { electric: 2 }, 9], ["Halo", 150, 150, { classic: 0, electric: 3 }, 7], ["12 Rue de la Lune-Rousse (2)", 140, 36, { classic: 1 }, 5],
	].forEach(([name, x, y, counts, docks], i) => station(velune, "Vélune", String(41 + i * 3), name, rounded(spot(x, y), 5), counts, { docks }));

	// Shared cars: each station says how many it has, and lists them one by one. The list is right.
	const carrosse = "fr-carrosse-haute-rive";
	[["Équinoxes", -240, 250, 3], ["Zénith", 300, -200, 1]].forEach(([name, x, y, figure], i) => {
		const p = rounded(spot(x, y), 5);
		const id = uuid(`carrosse station ${name}`);
		station(carrosse, "Carrosse Haute-Rive", id, name, p, { 8: figure }, { figure, formFactors: ["CAR"] });
		vehicle(carrosse, "Carrosse Haute-Rive", `carrosse ${name} a`, "8", "CAR", i === 0 ? "COMBUSTION" : "HYBRID", p, { stationId: id });
		vehicle(carrosse, "Carrosse Haute-Rive", `carrosse ${name} b`, "11", "CAR", "ELECTRIC", p, { stationId: id });
	});

	// Scooters and bikes left in the street, told one by one. Its parking spots each claim a few more: nothing stands there.
	const filante = "fr-filante-sainte-lune";
	const link = "https://go.filante.example.org/vehicles/";
	const street = [[-300, -330, 3, 1], [-160, -300, 2, 0], [120, -340, 4, 0], [330, -250, 1, 2], [-330, -90, 2, 1], [-170, -110, 3, 0], [100, -120, 2, 2], [340, -60, 3, 0], [-320, 130, 1, 1], [-140, 120, 4, 0], [70, 190, 2, 1], [330, 170, 2, 0], [-200, 330, 1, 2], [180, 330, 3, 0]];
	street.forEach(([x, y, scooters, bikes], spotNumber) => {
		for (let i = 0; i < scooters; i++) vehicle(filante, "Filante sainte-lune", `filante ${spotNumber} scooter ${i}`, "filante_scooter", "SCOOTER_STANDING", "ELECTRIC", near(x, y, 6), { link });
		for (let i = 0; i < bikes; i++) vehicle(filante, "Filante sainte-lune", `filante ${spotNumber} bike ${i}`, "filante_bicycle", "BICYCLE", "ELECTRIC_ASSIST", near(x, y, 6), { link });
	});
	vehicle(filante, "Filante sainte-lune", "filante reserved", "filante_scooter", "SCOOTER_STANDING", "ELECTRIC", near(-20, -150, 4), { link, reserved: true });
	vehicle(filante, "Filante sainte-lune", "filante disabled", "filante_bicycle", "BICYCLE", "ELECTRIC_ASSIST", near(210, 90, 4), { link, disabled: true });
	[[-90, -260], [200, -180], [-280, 40], [30, 110], [260, 260], [-60, 360]].forEach(([x, y], i) => {
		station(filante, "Filante sainte-lune", uuid(`filante parking ${i}`), `Filante parking ${i + 1}`, rounded(spot(x, y), 5), { filante_scooter: 2 + (i % 3), filante_bicycle: i % 2 }, { formFactors: ["SCOOTER_STANDING", "BICYCLE"] });
	});

	// Scooters and bikes that stand at their operator's spots: some have a name, most only a code.
	const sillage = "fr-sillage-sainte-lune";
	const spots = [
		["Éclipses", 35, -45, 3, 2, "Place des Éclipses"], ["saintelune_parking_Arceau_20417_zidSIL01K4Q", -190, 60, 2, 1], ["saintelune_parking_Arceau_20561_zidSIL07B2X", 210, -280, 1, 1],
		["Marées", -120, -225, 2, 2, "Rue des Marées"], ["saintelune_parking_Arceau_20733_zidSIL11M9D", 290, 310, 0, 0],
	];
	spots.forEach(([name, x, y, scooters, bikes, address], i) => {
		const p = rounded(spot(x, y), 5);
		const id = name.includes("_") ? name : String(7_310 + i * 11);
		station(sillage, "sillage", id, name, p, { scooter: scooters, bike: bikes }, { address, formFactors: ["SCOOTER_STANDING", "BICYCLE"] });
		for (let n = 0; n < scooters; n++) vehicle(sillage, "sillage", `sillage ${i} scooter ${n}`, "scooter", "SCOOTER_STANDING", "ELECTRIC", near(x, y, 3), { stationId: id });
		for (let n = 0; n < bikes; n++) vehicle(sillage, "sillage", `sillage ${i} bike ${n}`, "bike", "BICYCLE", "ELECTRIC_ASSIST", near(x, y, 3), { stationId: id });
	});
	[[-350, 290, 2, 0], [130, -30, 1, 1], [-30, 320, 1, 0]].forEach(([x, y, scooters, bikes], i) => {
		for (let n = 0; n < scooters; n++) vehicle(sillage, "sillage", `sillage street ${i} scooter ${n}`, "scooter", "SCOOTER_STANDING", "ELECTRIC", near(x, y, 5));
		for (let n = 0; n < bikes; n++) vehicle(sillage, "sillage", `sillage street ${i} bike ${n}`, "bike", "BICYCLE", "ELECTRIC_ASSIST", near(x, y, 5));
	});

	const providers = [
		provider(velune, "Vélune", "Vélune", "https://velune.example.org", [type("classic", "Vélo", "BICYCLE", "HUMAN", "ANY_STATION"), type("electric", "Vélo à assistance électrique", "BICYCLE", "ELECTRIC_ASSIST", "ANY_STATION")]),
		provider(carrosse, "Carrosse Haute-Rive", "Carrosse Haute-Rive", "https://haute-rive.carrosse.example.org/", [type("8", "Citadine", "CAR", "COMBUSTION", "ANY_STATION"), type("11", "Citadine électrique", "CAR", "ELECTRIC", "ANY_STATION"), type("13", "Familiale", "CAR", "HYBRID", "ANY_STATION")]),
		provider(filante, "Filante sainte-lune", "Filante sainte-lune", "https://filante.example.org", [type("filante_scooter", "Trottinette", "SCOOTER_STANDING", "ELECTRIC", "NONE"), type("filante_bicycle", "Vélo", "BICYCLE", "ELECTRIC_ASSIST", "NONE")], "https://filante.example.org/"),
		provider(sillage, "sillage", "sillage", "https://sillage.example.org", [type("scooter", "Trottinette", "SCOOTER_STANDING", "ELECTRIC", "NONE"), type("bike", "Vélo", "BICYCLE", "ELECTRIC_ASSIST", "NONE")]),
	];
	for (const p of providers) {
		const points = [...stations, ...vehicles].filter((e) => e.providerId === p.id).map((e) => ({ lat: e.lat, lon: e.lon }));
		p.bbox = box(points);
	}
	return {
		providerGroups: providers.map((p) => ({ id: p.groupId, name: p.groupId, providers: [p.id], formFactors: p.formFactors })),
		providers, stations, vehicles, zones: [],
	};
}

answer("transit_rentals", motisRentals());

// ----- Messages of the networks -----

/**
 * What three networks say on one evening, each message with the town and the lines it was given for: one line has ten
 * of them, about a strike that day, others to come, a market, a fare. They are what MOTIS hands on of a feed's alerts.
 */
function alerts() {
	const day = (d, time = "03:00:00") => `2026-12-${String(d).padStart(2, "0")}T${time}Z`;
	const nights = [];
	// Works at night from Monday to Thursday: from half past eleven to five, in Paris.
	for (let d = 7; d <= 31; d++) if ([1, 2, 3, 4].includes(new Date(Date.UTC(2026, 11, d)).getUTCDay())) nights.push({ start: day(d, "22:30:00"), end: d === 31 ? "2027-01-01T04:00:00Z" : day(d + 1, "04:00:00") });
	const one = (town, lines, headerText, descriptionText, more = {}) => ({ town, lines, headerText, descriptionText, effect: more.effect ?? "UNKNOWN_EFFECT", cause: more.cause ?? "UNKNOWN_CAUSE", impactPeriod: more.periods ?? [], ...(more.url ? { url: more.url } : {}) });
	const info = "https://astrolabe.example.org/infos-trafic";
	return [
		one("Sainte-Lune", ["T1"], "Courses non assurées", "Faute de conducteurs disponibles, plusieurs départs de la ligne T1 ne sont pas assurés ce soir. Les horaires en temps réel sont à jour dans l'application.", { effect: "REDUCED_SERVICE", cause: "OTHER_CAUSE", periods: [{ start: day(17, "15:00:00"), end: day(18, "01:00:00") }], url: `${info}/t1` }),
		one("Sainte-Lune", ["T1"], "⚠️ Tram T1 : perturbations", "<p>Le trafic est perturb&eacute; entre Pers&eacute;ides et Observatoire en raison d'une panne de signalisation.<br>Les trams circulent normalement sur le reste de la ligne.</p>", { effect: "SIGNIFICANT_DELAYS", cause: "TECHNICAL_PROBLEM", periods: [{ start: day(17, "19:40:00") }], url: `${info}/t1` }),
		one("Sainte-Lune", ["T1"], "ASCENSEURS", "L'ascenseur de la station Éclipses, côté place, est hors service jusqu'au 23/12. Merci d'utiliser celui de la rue des Sélénites.", { effect: "ACCESSIBILITY_ISSUE", cause: "MAINTENANCE", periods: [{ start: day(9), end: day(23, "23:00:00") }] }),
		{ town: "Sainte-Lune", lines: ["T1"], headerText: MOVED_STOP.headerText, descriptionText: MOVED_STOP.descriptionText, effect: MOVED_STOP.effect, cause: MOVED_STOP.cause, impactPeriod: MOVED_STOP.impactPeriod, url: MOVED_STOP.url },
		one("Sainte-Lune", ["T1", "5"], "Marché des Marées", "Tous les samedis, de 6h à 14h, l'arrêt Marées est reporté rue du Périgée en raison du marché.", { effect: "STOP_MOVED", cause: "OTHER_CAUSE" }),
		one("Sainte-Lune", ["12"], "Bus 12 : déviation", "En direction de Gare de Sainte-Lune, l'arrêt Apogée n'est pas desservi en raison d'une déviation.", { effect: "DETOUR", cause: "CONSTRUCTION", periods: [{ start: day(15), end: day(19, "20:00:00") }] }),
		one("Sainte-Lune", ["12"], "Ligne 12 : itinéraire scindé", "<p>Ce soir &agrave; partir de 21h, en raison de travaux sur le boulevard du Z&eacute;nith, la ligne&nbsp;12 circulera en deux parties&nbsp;:</p><ul><li>de Capitainerie &agrave; Z&eacute;nith</li><li>de Aurore &agrave; Gare de Sainte-Lune</li></ul><p>Les arr&ecirc;ts Apog&eacute;e et Solstice ne sont pas desservis.</p>", { effect: "MODIFIED_SERVICE", cause: "CONSTRUCTION", periods: [{ start: day(17, "20:00:00"), end: day(18, "04:00:00") }] }),
		one("Sainte-Lune", ["5"], "Report de l'arrêt Lavoir", "L'arrêt Lavoir est reporté de 40 mètres, à l'angle de la rue du Gnomon, pendant les travaux du cours des Équinoxes.", { effect: "STOP_MOVED", cause: "CONSTRUCTION", periods: [{ start: day(1) }] }),
		one("Sainte-Lune", ["R2"], "Ligne R2 : grève locale", "En raison d'un mouvement social local, les trains ne circulent pas entre Val-d'Aurore et Clair-de-Terre. Le reste de la ligne circule normalement.", { effect: "REDUCED_SERVICE", cause: "STRIKE", periods: [{ start: day(17), end: day(18) }] }),
		one("Sainte-Lune", ["R2"], "R2 : Sainte-Lune ↔ Clair-de-Terre 07/12-01/01", "En raison de travaux de nuit, la circulation des trains est interrompue entre Gare de Sainte-Lune et Clair-de-Terre à partir de 23h30, du lundi au jeudi.", { effect: "NO_SERVICE", cause: "MAINTENANCE", periods: nights }),
		one("Sainte-Lune", ["R2"], "Vacances 2026", "Du lundi 21 décembre au dimanche 3 janvier, les trains de la ligne R2 circulent selon les horaires des vacances scolaires.", { effect: "MODIFIED_SERVICE", cause: "HOLIDAY" }),
		one("Port-Solstice", ["B"], "Grève du 17/12", "En raison d'un mouvement social, le trafic est très perturbé sur l'ensemble du réseau jeudi 17 décembre : prévoir un tram sur deux sur la ligne B.", { effect: "REDUCED_SERVICE", cause: "STRIKE", periods: [{ start: day(17), end: day(18, "02:00:00") }] }),
		one("Port-Solstice", ["B"], "Grève du 19/12", "Un préavis de grève a été déposé pour le samedi 19 décembre. Le trafic sera perturbé sur la ligne B.", { effect: "REDUCED_SERVICE", cause: "STRIKE", periods: [{ start: day(19), end: day(20, "02:00:00") }] }),
		one("Port-Solstice", ["A", "B"], "🟠 Manifestations 19/12", "En raison de manifestations en centre-ville, la ligne B sera interrompue entre Grand Quai et Sémaphore samedi 19 décembre de 14h à 18h.", { effect: "NO_SERVICE", cause: "DEMONSTRATION", periods: [{ start: day(19, "13:00:00"), end: day(19, "17:00:00") }] }),
		one("Port-Solstice", ["B"], "Horaires de fêtes", "Du 24/12 au 01/01, la ligne B circule selon les horaires du dimanche.", { effect: "MODIFIED_SERVICE", cause: "HOLIDAY" }),
		one("Port-Solstice", ["B"], "Travaux d'hiver 21/12-08/01", "La ligne B est limitée à Balises pendant le remplacement des rails du pont tournant.", { effect: "MODIFIED_SERVICE", cause: "CONSTRUCTION", periods: [{ start: day(21), end: "2027-01-08T22:00:00Z" }] }),
		one("Port-Solstice", ["B"], "Marché de Noël 20/12", "Dimanche 20 décembre, l'arrêt Balises est reporté quai du Levant de 8h à 20h.", { effect: "STOP_MOVED", cause: "OTHER_CAUSE", periods: [{ start: day(20, "07:00:00"), end: day(20, "19:00:00") }] }),
		one("Port-Solstice", ["B"], "Nouvel An", "Dans la nuit du 31 décembre au 1er janvier, la ligne B circule toute la nuit.", { effect: "ADDITIONAL_SERVICE", cause: "HOLIDAY", periods: [{ start: day(31, "19:00:00"), end: "2027-01-01T05:00:00Z" }] }),
		one("Port-Solstice", ["A", "B", "C"], "Tarifs 2027", "À partir du 1er janvier, le ticket à l'unité passe à 1,80 €."),
		one("Port-Solstice", ["B"], "Station Sémaphore : fermeture 22/12", "La station Sémaphore est fermée mardi 22 décembre pour le remplacement de ses portes.", { effect: "NO_SERVICE", cause: "MAINTENANCE", periods: [{ start: day(22), end: day(23) }] }),
		one("Port-Solstice", ["B"], "Coupure de courant 18/12", "Vendredi 18 décembre de 9h à 11h, la ligne B est interrompue pour une intervention sur l'alimentation électrique.", { effect: "NO_SERVICE", cause: "MAINTENANCE", periods: [{ start: day(18, "08:00:00"), end: day(18, "10:00:00") }] }),
		one("Port-Solstice", ["A"], "Ligne A : travaux de voie", "Jusqu'au 19/12, la ligne A est limitée à Balises en soirée. Correspondance par bus entre Balises et Corniche.", { effect: "MODIFIED_SERVICE", cause: "CONSTRUCTION" }),
		one("Port-Solstice", ["C"], "Bornes de validation", "Les bornes de validation de la ligne C sont en cours de remplacement. Validez auprès du conducteur."),
		one("Port-Solstice", ["A", "C"], "Agence commerciale", "L'agence du Grand Quai est fermée le jeudi après-midi jusqu'à la fin de l'année."),
		one("Clair-de-Terre", ["3"], "Ligne 3 : retards", "En raison d'un accident rue du Levant, des retards sont à prévoir sur la ligne 3.", { effect: "SIGNIFICANT_DELAYS", cause: "ACCIDENT", periods: [{ start: day(17, "20:10:00") }] }),
		one("Clair-de-Terre", ["3"], "Arrêt Phare supprimé", "L'arrêt Phare est supprimé à compter du 04/01."),
		one("Clair-de-Terre", ["1", "3"], "Escalator en panne", "L'escalator de la gare routière est en panne. Un ascenseur est à votre disposition côté quai."),
	];
}

answer("alerts", alerts());

// ----- Inside a building: Overpass -----

/**
 * The plan inside the station, as Overpass answers `out geom tags` for what OpenStreetMap maps indoors. The station
 * is not in OpenStreetMap, nor is anything here: the numbers of its elements are negative, as editors number what
 * has not been sent to it.
 */
function indoorPlan() {
	const [west, south] = [470, 1190];
	const [long, deep, room] = [132, 36, 10];
	const here = (x, y) => rounded(spot(west + x, south + y), 6);
	const elements = [];
	let number = 0;
	const node = (x, y, tags) => elements.push({ type: "node", id: --number, ...here(x, y), tags });
	const outline = (x, y, w, h) => {
		const points = [here(x, y), here(x + w, y), here(x + w, y + h), here(x, y + h)];
		return [...points, points[0]];
	};
	const way = (points, tags) => {
		const lats = points.map((p) => p.lat);
		const lons = points.map((p) => p.lon);
		elements.push({ type: "way", id: --number, bounds: { minlat: Math.min(...lats), minlon: Math.min(...lons), maxlat: Math.max(...lats), maxlon: Math.max(...lons) }, geometry: points, tags });
	};
	// What the rooms of the ground floor are, from the west; the others have no name, or only a number.
	const shops = [
		{ name: "Hall Nord" }, { name: "Billetterie", shop: "ticket" }, { name: "Au Croissant de Lune", shop: "bakery" }, { name: "Presse des Voyageurs", shop: "newsagent" }, { name: "Salle d'attente", amenity: "waiting_room" },
		{ name: "Toilettes", amenity: "toilets", fee: "yes" }, { name: "Le Buffet de la Gare", amenity: "restaurant" }, { name: "Consigne", amenity: "luggage_locker" }, { name: "Objets trouvés" }, { name: "Hall Sud" },
		{ name: "Café des Correspondances", amenity: "cafe" }, { name: "Fleurs du Quai", shop: "florist" }, { name: "Orbite Location", amenity: "car_rental" },
	];
	const floors = [["-1", 15], ["0", 17], ["1", 4], ["2", 2]];
	for (const [level, count] of floors) {
		for (let i = 0; i < count; i++) {
			for (const north of [false, true]) {
				const x = 6 + i * 7;
				const y = north ? deep - room : 0;
				const tags = { indoor: "room", level };
				const shop = level === "0" && shops[i * 2 + (north ? 1 : 0)];
				if (shop) Object.assign(tags, shop);
				else if (level === "-1" && i % 4 === 0) tags.ref = `S${String(i * 2 + (north ? 2 : 1)).padStart(2, "0")}`;
				if (level === "1" && i === 0) tags.level = "0;1";
				if (level === "-1" && i === 14) tags.level = "-1;0";
				if (!shop && i % 3 === 1) tags.access = "private";
				way(outline(x, y, 7, room), tags);
				// A door onto the corridor, for the rooms of the two floors people walk through.
				if (level === "0" || (level === "-1" && i < 2)) node(x + 3.5, north ? y : room, { door: north ? "sliding" : "hinged", indoor: "door", level, ...(shop && north ? { automatic_door: "motion", wheelchair: "yes" } : {}) });
			}
		}
	}
	// The corridor between the two rows, in stretches, on the two floors people walk through.
	for (const level of ["-1", "0"]) for (let i = 0; i < 11; i++) way(outline(i * 12, room, 12, deep - 2 * room), { indoor: "corridor", level });
	// A room whose outline is not closed is no room.
	way(outline(125, 0, 7, room).slice(0, 4), { indoor: "room", level: "0", name: "Local technique" });
	way(outline(0, 0, long, deep), { indoor: "level", level: "0" });
	for (let i = 0; i < 9; i++) way([here(6 + i * 14, room), here(6 + i * 14 + 5, room)], { indoor: "wall", level: i % 2 === 0 ? "0" : "-1" });
	way(outline(0, room, 6, deep - 2 * room), { indoor: "area", level: "0", name: "Parvis couvert" });
	way(outline(126, room, 6, deep - 2 * room), { indoor: "area", level: "-1;0", name: "Accès aux quais" });
	// The way in, the lifts, and what stands in the hall.
	for (const [x, kind] of [[0, "main"], [66, "yes"], [132, "exit"]]) node(x, deep / 2, { entrance: kind, door: "sliding", automatic_door: "motion", level: "0", wheelchair: "yes", railway: "train_station_entrance", name: kind === "main" ? "Entrée Boulevard du Zénith" : undefined });
	for (const x of [20, 62, 104]) node(x, deep / 2, { highway: "elevator", level: "-1;0", wheelchair: "yes" });
	node(40, deep / 2 + 3, { amenity: "photo_booth", level: "0", name: "Cabine photo" });
	node(52, deep / 2 - 3, { amenity: "vending_machine", level: "0", vending: "public_transport_tickets", name: "Billets Astrolabe", operator: "Astrolabe" });
	node(88, deep / 2 + 2, { amenity: "parcel_locker", level: "-1", name: "Relais des Sélénites" });
	node(96, deep / 2 - 2, { tourism: "information", information: "board", level: "0" });
	for (let i = 0; i < 4; i++) node(14 + i * 30, deep + 6, { railway: "stop", public_transport: "stop_position", train: "yes", level: "0", name: "Gare de Sainte-Lune", local_ref: String(i + 1) });
	// A hall drawn in two parts.
	elements.push({
		type: "relation", id: --number, bounds: { minlat: here(0, 0).lat, minlon: here(0, 0).lon, maxlat: here(long, deep).lat, maxlon: here(long, deep).lon },
		members: [{ type: "way", ref: --number, role: "outer", geometry: outline(30, room, 30, deep - 2 * room) }, { type: "way", ref: --number, role: "outer", geometry: outline(72, room, 24, deep - 2 * room) }, { type: "way", ref: --number, role: "inner", geometry: outline(40, room + 4, 6, 6) }],
		tags: { type: "multipolygon", indoor: "area", level: "0", name: "Salle des pas perdus" },
	});
	for (const e of elements) for (const key of Object.keys(e.tags)) if (e.tags[key] === undefined) delete e.tags[key];
	return { version: 0.6, generator: "Overpass API 0.7.62.8 e802775f", osm3s: { timestamp_osm_base: "2026-12-17T11:58:12Z", copyright: "Made up for the tests: none of it is in OpenStreetMap." }, elements };
}

answer("overpass_indoor", indoorPlan());

// ----- Traffic: TomTom's incidents -----

/** TomTom's Traffic Incidents (Orbis), `incidents/details` in the town. */
function incidents() {
	const along = (points) => points.flatMap((p, i) => (i === 0 ? [] : drawn(points[i - 1], p).slice(i === 1 ? 0 : 1))).map((p) => rounded(at(...bent(p)), 5)).map((p) => [p.lon, p.lat]);
	const one = (text, iconCategory, code, points, from, to, more = {}) => {
		const coordinates = along(points);
		const line = coordinates.map(([lon, lat]) => ({ lat, lon }));
		return {
			type: "Feature",
			properties: {
				id: token(`incident ${text}`, 32), iconCategory, magnitudeOfDelay: more.magnitude ?? "undefined", events: [{ code, description: text, iconCategory }],
				startTime: more.start ?? paris(NOW - 25 * 60_000), endTime: more.end ?? paris(NOW + 40 * 60_000), from, to, lengthInMeters: round(lengthOf(line), 1), delayInSeconds: more.delay ?? 0, roadNumbers: more.roads ?? [],
				timeValidity: "present", probabilityOfOccurrence: more.sure ?? "certain", numberOfReports: more.reports ?? null, lastReportTime: more.reports ? paris(NOW - 6 * 60_000) : null,
			},
			geometry: coordinates.length === 1 ? { type: "Point", coordinates: coordinates[0] } : { type: "LineString", coordinates },
		};
	};
	return {
		incidents: [
			one("Circulation en accordéon", "jam", 108, [[420, -210], [420, -30], [420, 240]], "Rue des Marées", "Cours des Équinoxes", { magnitude: "minor", delay: 96, roads: ["D12"] }),
			one("Bouchon", "jam", 101, [[-55, 742], [250, 742]], "Rue des Sélénites", "Rue de la Grande-Ourse", { magnitude: "moderate", delay: 214, reports: 3, sure: "probable" }),
			one("Travaux", "roadWorks", 701, [[-250, 240], [-55, 240]], "Rue du Gnomon", "Rue des Sélénites", { start: paris(NOW - 9 * 86_400_000), end: paris(NOW + 5 * 86_400_000) }),
			one("Route barrée", "roadClosed", 401, [[-250, -30], [-55, -30]], "Rue du Gnomon", "Place des Éclipses", { start: paris(NOW - 3 * 86_400_000), end: paris(NOW + 6 * 86_400_000), magnitude: "unknown" }),
			one("Voie fermée", "laneClosed", 500, [[250, 480], [250, 742]], "Rue des Perséides", "Cours des Trois-Comètes", { delay: 31 }),
			one("Travaux", "roadWorks", 701, [[420, 960]], "Avenue de la Voie-Lactée", "Avenue de la Voie-Lactée", { end: paris(NOW + 2 * 86_400_000) }),
		],
	};
}

answer("tomtom_incidents", incidents());

// ----- The drives out of town -----

/** A smooth road through points of the plan, one point every [step] meters or so. */
function curve(points, step) {
	const out = [];
	const mix = (a, b, c, d, t) => 0.5 * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t * t * t);
	for (let i = 0; i < points.length - 1; i++) {
		const [p0, p1, p2, p3] = [points[Math.max(0, i - 1)], points[i], points[i + 1], points[Math.min(points.length - 1, i + 2)]];
		const count = Math.max(1, Math.round(Math.hypot(p2[0] - p1[0], p2[1] - p1[1]) / step));
		for (let k = i === 0 ? 0 : 1; k <= count; k++) out.push([mix(p0[0], p1[0], p2[0], p3[0], k / count), mix(p0[1], p1[1], p2[1], p3[1], k / count)]);
	}
	return out;
}

/**
 * A drive as its roads one after the other: the line, where each road begins on it, how far along and how long after
 * the start each point is. A road's `pace` is in meters a second; `slow` gives stretches of it where traffic holds
 * it back, as `[from, to, share of the pace]` along the road, 0 to 1.
 */
function drive(roads) {
	const line = [];
	const of = [];
	for (const [n, road] of roads.entries()) {
		const points = curve(road.points, road.step ?? 35).map((p) => rounded(at(...bent(p)), 5));
		road.from = Math.max(0, line.length - 1);
		for (const p of points) {
			if (line.length > 0 && line.at(-1).lat === p.lat && line.at(-1).lon === p.lon) continue;
			line.push(p);
			of.push(n);
		}
		road.to = line.length - 1;
	}
	const along = [0];
	const clock = [0];
	const free = [0];
	const held = [];
	for (let i = 1; i < line.length; i++) {
		const road = roads[of[i]];
		const share = (i - road.from) / Math.max(1, road.to - road.from);
		const slow = (road.slow ?? []).find(([a, b]) => share >= a && share < b)?.[2] ?? 1;
		const meters = quick(line[i - 1], line[i]);
		along.push(along[i - 1] + meters);
		free.push(free[i - 1] + meters / road.pace);
		clock.push(clock[i - 1] + meters / (road.pace * slow));
		held.push(slow);
	}
	return { line, of, along, clock, free, held };
}

const far = (meters) => (meters >= 950 ? `${String(round(meters / 1000, meters >= 9_500 ? 0 : 1)).replace(".", ",")} kilomètre${meters >= 1_950 ? "s" : ""}` : `${Math.max(50, Math.round(meters / 50) * 50)} mètres`);

/** Mapbox's Directions API, `driving-traffic` with steps, voice and banner instructions, and annotations. */
function mapboxDrive() {
	const roads = [
		{ name: "Quai des Syzygies", cls: "street", pace: 7, urban: true, points: [START, [-430, -380]], turn: ["depart", null, "Dirigez-vous vers l'ouest sur Quai des Syzygies"] },
		{ name: "Rue de la Petite-Ourse", cls: "street", limit: 30, pace: 6.6, urban: true, points: [[-430, -380], [-430, -210], [-430, -30], [-430, 240], [-430, 480], [-430, 742]], turn: ["turn", "right", "Tournez à droite sur Rue de la Petite-Ourse"] },
		{ name: "Route de Clair-de-Terre", ref: "D 12", cls: "secondary", limit: 50, pace: 11.8, urban: true, slow: [[0.1, 0.5, 0.6]], points: [[-430, 742], [-640, 756], [-900, 800], [-1200, 870], [-1500, 950]], turn: ["turn", "left", "Tournez à gauche sur Route de Clair-de-Terre/D 12"] },
		{ name: "Route de Clair-de-Terre", ref: "D 12", cls: "secondary", limit: 80, pace: 20.5, points: [[-1500, 950], [-2400, 1180], [-3600, 1350], [-4900, 1900], [-6300, 2250], [-7700, 2900], [-9000, 3200]], turn: ["roundabout", "straight", "Au rond-point, prenez la 2e sortie sur D 12", 2] },
		{ name: "", ref: "N 496", cls: "trunk", limit: 90, pace: 24.2, slow: [[0.3, 0.42, 0.55], [0.42, 0.5, 0.3], [0.86, 1, 0.7]], destinations: "N 496: Clair-de-Terre, Port-Solstice", points: [[-9000, 3200], [-9300, 3420], [-10400, 3900], [-12200, 4300], [-14000, 5200], [-16100, 5800], [-18500, 6600]], turn: ["on ramp", "slight right", "Prenez la bretelle à droite vers N 496 : Clair-de-Terre"] },
		{ name: "", cls: "trunk_link", limit: 50, pace: 12.5, destinations: "Clair-de-Terre-Centre", points: [[-18500, 6600], [-18900, 6820], [-19500, 6900]], turn: ["off ramp", "slight right", "Prenez la sortie vers Clair-de-Terre-Centre"] },
		{ name: "Avenue du Clair-Matin", cls: "tertiary", limit: 50, pace: 10.4, urban: true, points: [[-19500, 6900], [-20000, 7050], [-20600, 7300]], turn: ["turn", "left", "Tournez à gauche sur Avenue du Clair-Matin"] },
		{ name: "Rue des Aubes", cls: "street", limit: 30, pace: 6.2, urban: true, points: [[-20600, 7300], [-20800, 7420], [-21000, 7500]], turn: ["turn", "right", "Tournez à droite sur Rue des Aubes"] },
	];
	const way = drive(roads);
	const { line, along, clock } = way;
	const last = line.length - 1;
	const lonLat = (p) => [p.lon, p.lat];
	const label = (road) => road.ref && road.name ? `${road.name}/${road.ref}` : road.ref || road.name || road.destinations;
	const turn = (i) => Math.round(bearing(line[i], line[Math.min(last, i + 1)]));
	// What is shown before a maneuver: where it leads, and for the slip road which lanes go there.
	const lanes = [["straight", false], ["straight", false], ["slight right", true]];
	const steps = roads.map((road, n) => {
		const next = roads[n + 1];
		const distance = round(round(along[road.to], 3) - round(along[road.from], 3), 3);
		const duration = round(round(clock[road.to], 3) - round(clock[road.from], 3), 3);
		const [type, modifier, instruction, exit] = road.turn;
		const coming = next ? { text: label(next), type: next.turn[0], modifier: next.turn[1] } : { text: "Vous êtes arrivé à votre destination", type: "arrive", modifier: "right" };
		const said = next ? next.turn[2] : "Vous êtes arrivé à votre destination, sur la droite";
		const voice = (meters, announcement) => ({ distanceAlongGeometry: round(meters, 1), announcement, ssmlAnnouncement: `<speak><amazon:effect name="drc"><prosody rate="1.08">${announcement}</prosody></amazon:effect></speak>` });
		const voices = [voice(distance, n === 0 ? `${instruction}, puis ${said.replace(/^./, (c) => c.toLowerCase())}` : `Continuez sur ${label(road)} pendant ${far(distance)}`)];
		if (distance > 1_800) voices.push(voice(1_000, `Dans 1 kilomètre, ${said.replace(/^./, (c) => c.toLowerCase())}`));
		if (distance > 600) voices.push(voice(350, `Dans ${far(350)}, ${said.replace(/^./, (c) => c.toLowerCase())}`));
		if (n > 0) voices.push(voice(Math.min(70, distance / 2), said));
		const banner = (meters, withLanes) => ({
			distanceAlongGeometry: round(meters, 1),
			primary: { text: coming.text, type: coming.type, ...(coming.modifier ? { modifier: coming.modifier } : {}), components: [{ text: coming.text, type: "text" }], ...(next?.turn[3] ? { degrees: 180, driving_side: "right" } : {}) },
			...(next?.destinations ? { secondary: { text: next.destinations.replace(/^.*: /, ""), type: coming.type, modifier: coming.modifier, components: [{ text: next.destinations.replace(/^.*: /, ""), type: "text" }] } } : {}),
			...(withLanes ? { sub: { text: "", components: lanes.map(([direction, active]) => ({ text: "", type: "lane", directions: [direction], active, ...(active ? { active_direction: direction } : {}) })) } } : { sub: null }),
		});
		const banners = [banner(distance, false)];
		if (next?.turn[0] === "on ramp") banners.push(banner(400, true));
		for (const b of banners) if (b.sub === null) delete b.sub;
		// Crossings along the road: the one it starts at, then one every so many points.
		const intersections = [];
		for (let i = road.from; i < road.to; i += i === road.from ? Math.max(1, Math.round((road.to - road.from) / (road.urban ? 5 : 3))) : Math.max(1, Math.round((road.to - road.from) / (road.urban ? 5 : 3)))) {
			const first = i === road.from;
			const crossing = { entry: n === 0 && first ? [true] : [false, true], bearings: n === 0 && first ? [turn(i)] : [(turn(Math.max(0, i - 1)) + 180) % 360, turn(i)], location: lonLat(line[i]) };
			if (!(n === 0 && first)) Object.assign(crossing, { in: 0, out: 1 });
			else crossing.out = 0;
			Object.assign(crossing, { geometry_index: i, is_urban: Boolean(road.urban), admin_index: 0, mapbox_streets_v8: { class: road.cls } });
			if (first && road.turn[0] === "on ramp") crossing.lanes = lanes.map(([direction, valid]) => ({ valid, active: valid, ...(valid ? { valid_indication: direction } : {}), indications: [direction] }));
			if (!first) Object.assign(crossing, { duration: round((clock[i] - clock[road.from]) / 6, 3), turn_weight: 2, turn_duration: 0.019, weight: round((clock[i] - clock[road.from]) / 5, 3) });
			intersections.push(crossing);
		}
		const step = {
			intersections,
			maneuver: { type, ...(modifier ? { modifier } : {}), instruction, ...(exit ? { exit } : {}), bearing_after: turn(road.from), bearing_before: road.from === 0 ? 0 : turn(road.from - 1), location: lonLat(line[road.from]) },
			name: road.name, ...(road.ref ? { ref: road.ref } : {}), ...(road.destinations ? { destinations: road.destinations } : {}),
			duration, distance, driving_side: "right", weight: round(duration * 1.12, 3), mode: "driving", geometry: polyline(line.slice(road.from, road.to + 1), 6),
			voiceInstructions: voices, bannerInstructions: banners, speedLimitUnit: "km/h", speedLimitSign: "vienna",
		};
		return step;
	});
	const end = roads.at(-1);
	steps.push({
		intersections: [{ in: 0, entry: [true], bearings: [(turn(last - 1) + 180) % 360], location: lonLat(line[last]), geometry_index: last, admin_index: 0 }],
		maneuver: { type: "arrive", modifier: "right", instruction: "Vous êtes arrivé à votre destination, sur la droite", bearing_after: 0, bearing_before: turn(last - 1), location: lonLat(line[last]) },
		name: end.name, duration: 0, distance: 0, driving_side: "right", weight: 0, mode: "driving", geometry: polyline([line[last], line[last]], 6), voiceInstructions: [], bannerInstructions: [],
	});
	// What is known of each stretch between two points: how full the road is, its limit, its length and the time on it.
	const annotation = { congestion_numeric: [], maxspeed: [], distance: [], duration: [] };
	for (let i = 1; i < line.length; i++) {
		const road = roads[way.of[i]];
		const slow = way.held[i - 1];
		annotation.congestion_numeric.push(way.of[i] === 0 ? null : slow < 0.4 ? 84 : slow < 0.6 ? 66 : slow < 0.8 ? 47 : (i * 7) % 23);
		annotation.maxspeed.push(road.limit ? { speed: road.limit, unit: "km/h" } : { unknown: true });
		annotation.distance.push(round(quick(line[i - 1], line[i]), 1));
		annotation.duration.push(round(clock[i] - clock[i - 1], 3));
	}
	const distance = round(steps.reduce((sum, s) => sum + s.distance, 0), 3);
	const duration = round(steps.reduce((sum, s) => sum + s.duration, 0), 3);
	const typical = round(way.free.at(-1) * 1.04, 3);
	const works = roads[4];
	const [a, b] = [works.from + Math.round((works.to - works.from) * 0.42), works.from + Math.round((works.to - works.from) * 0.5)];
	const lats = line.slice(a, b + 1).map((p) => p.lat);
	const lons = line.slice(a, b + 1).map((p) => p.lon);
	const leg = {
		via_waypoints: [], admins: [{ iso_3166_1_alpha3: "FRA", iso_3166_1: "FR" }], annotation,
		incidents: [{
			id: token("mapbox incident", 16, "0123456789"), type: "construction", description: "Travaux sur N 496 : voie de droite fermée", long_description: "Travaux sur N 496 en direction de Clair-de-Terre : la voie de droite est fermée sur 800 mètres.",
			creation_time: "2026-12-17T06:12:00Z", start_time: "2026-12-14T05:00:00Z", end_time: "2026-12-19T17:00:00Z", impact: "minor", sub_type: "CONSTRUCTION", alertc_codes: [701], traffic_codes: { incident_primary_code: 701 },
			lanes_blocked: ["RIGHT"], closed: false, congestion: { value: 84 }, geometry_index_start: a, geometry_index_end: b, iso_3166_1_alpha2: "FR", iso_3166_1_alpha3: "FRA", affected_road_names: ["N 496"],
			south: Math.min(...lats), west: Math.min(...lons), north: Math.max(...lats), east: Math.max(...lons),
		}],
		weight_typical: round(typical * 1.12, 3), duration_typical: typical, weight: round(duration * 1.12, 3), duration, steps, distance, summary: "D 12, N 496",
	};
	return {
		routes: [{ weight_typical: leg.weight_typical, duration_typical: typical, weight_name: "auto", weight: leg.weight, duration, distance, legs: [leg], geometry: polyline(line, 6), voiceLocale: "fr-FR" }],
		waypoints: [{ distance: 1.2, name: "Quai des Syzygies", location: lonLat(line[0]) }, { distance: 2.7, name: "Rue des Aubes", location: lonLat(line[last]) }],
		code: "Ok", uuid: token("mapbox drive", 22, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"),
	};
}

answer("mapbox_drive", mapboxDrive());

/** HERE's Routing API v8, by car: actions, turn-by-turn actions, spans with the speed limits, tolls. */
function hereDrive() {
	const kmh = (v) => round(v / 3.6, 7);
	const roads = [
		{ name: "Quai des Syzygies", limit: 50, pace: 8.4, step: 30, points: [START, [-250, -380], [-55, -380], [250, -380], [420, -380]], turn: ["depart"] },
		{ name: "Boulevard du Zénith", limit: 50, pace: 8.8, step: 30, points: [[420, -380], [420, -30], [420, 240], [420, 742], [420, 1166]], turn: ["turn", "left", "quite"] },
		{ name: "Route de l'Observatoire", number: "D 204", limit: 80, pace: 20.8, step: 60, points: [[420, 1166], [640, 1620], [1300, 2300], [2500, 3250], [4100, 4300], [6200, 5200]], turn: ["continue"] },
		{ number: "A97", toward: "Port-Solstice", ramp: true, limit: 90, pace: 21.5, step: 60, points: [[6200, 5200], [6480, 5500], [6660, 5900], [6900, 6500]], turn: ["ramp", "right", "light"] },
		{ name: "L'Équinoxiale", number: "A97", toward: "Port-Solstice", motorway: true, limit: 130, pace: 34.6, step: 260, slower: [[0.36, 0.44, 110]], points: [[6900, 6500], [12000, 13500], [20500, 23000], [32900, 36500], [47000, 52000], [59000, 68500], [73000, 84000], [86000, 101000], [101000, 119500], [114000, 137000], [128000, 156000], [143000, 176000]], turn: ["continue"] },
		{ toward: "Port-Solstice-Centre", exit: "14", ramp: true, limit: 70, pace: 17.5, step: 50, points: [[143000, 176000], [143500, 176850], [144200, 177500]], turn: ["exit", "right", "light"] },
		{ name: "Avenue des Balises", number: "D 31", limit: 80, pace: 18.6, step: 60, points: [[144200, 177500], [145100, 178900], [146600, 180900], [148500, 183200]], turn: ["turn", "right", "quite"] },
		{ name: "Quai du Levant", limit: 50, pace: 9.2, step: 30, points: [[148500, 183200], [149300, 184200], [150000, 185000]], turn: ["turn", "left", "quite"] },
	];
	const way = drive(roads);
	const { line, along, clock } = way;
	const last = line.length - 1;
	const fr = (value) => [{ value, language: "fr" }];
	const describe = (road) => ({
		...(road.name ? { name: fr(road.name) } : {}), ...(road.number ? { number: [{ value: road.number, language: "fr", ...(road.motorway || road.ramp ? { routeType: 1 } : { routeType: 3 }) }] } : {}),
		...(road.toward ? { toward: fr(road.toward) } : {}), type: road.motorway || road.ramp ? "highway" : road.limit <= 50 ? "urban" : "rural",
	});
	const label = (road) => [road.name, road.number].filter(Boolean).join("/") || road.toward;
	const howFar = (meters) => (meters >= 1_000 ? `${round(meters / 1000, meters >= 10_000 ? 0 : 1)} km` : `${meters} m`);
	const lengths = roads.map((road) => Math.round(along[road.to]) - Math.round(along[road.from]));
	const durations = roads.map((road) => Math.round(clock[road.to]) - Math.round(clock[road.from]));
	const actions = roads.map((road, n) => {
		const [action, direction, severity] = road.turn;
		const text = n === 0 ? `Dirigez-vous vers Boulevard du Zénith sur ${road.name}.`
			: action === "ramp" ? `Prenez la bretelle à droite en direction de ${road.number}/${road.toward}.`
			: action === "exit" ? `Prenez la sortie ${road.exit} en direction de ${road.toward}.`
			: action === "continue" ? `Continuez sur ${label(road)}${road.toward ? ` en direction de ${road.toward}` : ""}.`
			: `Tournez à ${SIDE[direction]} sur ${label(road)}.`;
		return { action, duration: durations[n], length: lengths[n], instruction: `${text} Continuez sur ${howFar(lengths[n])}.`, offset: road.from, ...(direction ? { direction, severity } : {}), ...(road.exit ? { exit: Number(road.exit) } : {}) };
	});
	actions.push({ action: "arrive", duration: 0, length: 0, instruction: "Arrivez à Quai du Levant. Votre destination est sur la droite.", offset: last });
	const turnByTurnActions = roads.map((road, n) => ({
		action: road.turn[0], duration: durations[n], length: lengths[n], offset: road.from, ...(road.turn[1] ? { direction: road.turn[1], severity: road.turn[2] } : {}),
		...(n > 0 ? { currentRoad: describe(roads[n - 1]) } : {}), nextRoad: describe(road),
		...(road.exit ? { exitSign: { number: fr(road.exit) } } : {}), ...(road.toward ? { signpost: { labels: [{ name: { value: road.toward, language: "fr" } }, ...(road.number ? [{ routeNumber: { value: road.number, language: "fr" } }] : [])] } } : {}),
		...(n > 0 ? { turnAngle: round(turnOf(bearing(line[road.from - 1], line[road.from]), bearing(line[road.from], line[road.from + 1])), 2) } : {}),
	}));
	turnByTurnActions.push({ action: "arrive", duration: 0, length: 0, offset: last, currentRoad: describe(roads.at(-1)) });
	// The limit changes with the road, and for a while on the motorway.
	const spans = [];
	for (const road of roads) {
		if (spans.at(-1)?.maxSpeed !== kmh(road.limit)) spans.push({ offset: road.from, maxSpeed: kmh(road.limit) });
		for (const [a, b, limit] of road.slower ?? []) {
			spans.push({ offset: road.from + Math.round((road.to - road.from) * a), maxSpeed: kmh(limit) });
			spans.push({ offset: road.from + Math.round((road.to - road.from) * b), maxSpeed: kmh(road.limit) });
		}
	}
	const length = lengths.reduce((a, b) => a + b, 0);
	const duration = durations.reduce((a, b) => a + b, 0);
	const place = (p) => ({ type: "place", location: { lat: p.lat, lng: p.lon }, originalLocation: { lat: p.lat, lng: p.lon } });
	const gate = (name, index) => ({ name, location: { lat: line[index].lat, lng: line[index].lon } });
	const price = { type: "value", currency: "EUR", value: 24.3 };
	return {
		routes: [{
			id: uuid("here drive"),
			sections: [{
				id: uuid("here drive section"), type: "vehicle", actions, turnByTurnActions,
				departure: { time: paris(NOW), place: place(line[0]) }, arrival: { time: paris(NOW + duration * 1000), place: place(line[last]) },
				summary: { duration, length, baseDuration: Math.round(way.free.at(-1)), typicalDuration: Math.round(way.free.at(-1) * 1.03), tolls: { total: price } },
				polyline: flexible(line, 6), spans,
				tolls: [{
					countryCode: "FRA", tollSystemRef: 0, tollSystem: "Autoroutes de l'Équinoxe",
					fares: [{ id: uuid("here fare"), name: "Autoroutes de l'Équinoxe", price, reason: "toll", paymentMethods: ["cash", "bankCard", "creditCard", "transponder", "travelersCheck"] }],
					tollCollectionLocations: [gate("Péage de l'Observatoire", roads[3].from + 2), gate("Péage de Port-Solstice", roads[5].from + 3)],
				}],
				tollSystems: [{ id: 7_014, name: "Autoroutes de l'Équinoxe" }],
				language: "fr-fr", transport: { mode: "car" },
			}],
		}],
	};
}

answer("here_drive", hereDrive());

// ----- Places: one restaurant as four services know it -----

/** A number of the town: all are in the range the French regulator keeps for fiction, 05 36 49 xx xx. */
const phone = (last) => `53649${last}`;
/** The same number as it is dialled in France, and from abroad. */
const national = (number) => `0${number}`.replace(/(\d\d)(?=\d)/g, "$1 ");
const international = (number) => `+33 ${number[0]} ${number.slice(1).replace(/(\d\d)(?=\d)/g, "$1 ")}`;

const RESTAURANT = { name: "Le Comptoir des Marées", number: "14", street: "Rue des Marées", plan: [-150, -198], phone: phone("0142"), site: "comptoir-des-marees.example.org" };

/** Where a service puts a place: a few meters from where another does. */
const nearby = (plan, east, north) => rounded(spot(plan[0] + east, plan[1] + north), 5);

/** Open from Tuesday to Saturday, at noon and in the evening; Mapbox only knows it opens at noon and closes at night. */
const OPEN_DAYS = [2, 3, 4, 5, 6];
const SERVICES = [["12:00", "14:00"], ["19:15", "22:00"]];

function mapboxId(text) {
	return Buffer.from(`urn:mbxpoi:${uuid(text)}`).toString("base64").replace(/=+$/, "");
}

/** What Mapbox says a place is in: its street, its quarter, its town, up to the country. */
function mapboxContext(number, street) {
	const id = (kind, text) => Buffer.from(`urn:mbx${kind}:${token(`${kind} ${text}`, 14, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")}`).toString("base64").replace(/=+$/, "");
	return {
		country: { id: id("plc", "France"), name: COUNTRY, country_code: "FR", country_code_alpha_3: "FRA" },
		region: { id: id("plc", REGION), name: REGION, region_code: "PS", region_code_full: "FR-PS" },
		postcode: { id: id("plc", POSTCODE), name: POSTCODE },
		place: { id: id("plc", TOWN), name: TOWN },
		neighborhood: { id: id("plc", QUARTER), name: QUARTER },
		...(number ? { address: { id: id("adr", `${number} ${street}`), name: `${number} ${street}`, address_number: number, street_name: street } } : {}),
		street: { id: id("rds", street), name: street },
	};
}

/** Mapbox's Search Box API, `forward`. */
function mapboxForward() {
	const poi = (name, number, street, plan, more = {}) => {
		const p = nearby(plan, 0, 0);
		const door = nearby(plan, 2, -7);
		return {
			type: "Feature", geometry: { coordinates: [p.lon, p.lat], type: "Point" },
			properties: {
				name, mapbox_id: mapboxId(name), feature_type: "poi", address: `${number} ${street}`, full_address: `${number} ${street}, ${POSTCODE} ${TOWN}, ${COUNTRY}`, place_formatted: `${POSTCODE} ${TOWN}, ${COUNTRY}`,
				context: mapboxContext(number, street), coordinates: { latitude: p.lat, longitude: p.lon, routable_points: [{ name: "default", latitude: door.lat, longitude: door.lon }] },
				language: "fr", maki: more.maki ?? "restaurant", poi_category: more.categories ?? ["Restaurant français", "Restaurant", "Nourriture", "Nourriture et boissons"], poi_category_ids: more.ids ?? ["french_restaurant", "restaurant", "food", "food_and_drink"],
				external_ids: {}, metadata: more.metadata ?? {}, operational_status: "active",
			},
		};
	};
	return {
		type: "FeatureCollection",
		features: [
			poi(RESTAURANT.name, RESTAURANT.number, RESTAURANT.street, RESTAURANT.plan, {
				metadata: { phone: national(RESTAURANT.phone), website: `https://${RESTAURANT.site}`, open_hours: { periods: OPEN_DAYS.map((day) => ({ open: { day, time: "1200" }, close: { day, time: "2200" } })) } },
			}),
			poi("Le Comptoir du Zénith", "41", "Boulevard du Zénith", [432, -52], { metadata: { phone: national(phone("0177")) } }),
			poi("Comptoir à Crêpes", "8", "Rue de la Lune-Rousse", [128, 36], { maki: "fast-food", categories: ["Crêperie", "Restauration rapide", "Nourriture et boissons"], ids: ["creperie", "fast_food", "food_and_drink"] }),
		],
	};
}

answer("mapbox_forward", mapboxForward());

/** A place's address as HERE writes it. */
function hereAddress(title, number, street, town = TOWN, postcode = POSTCODE) {
	const line = [number, street].filter(Boolean).join(" ");
	return {
		label: [title, line, `${postcode} ${town}`, COUNTRY].filter(Boolean).join(", "), countryCode: "FRA", countryName: COUNTRY, state: REGION, county: COUNTY, city: town, ...(town === TOWN ? { district: QUARTER } : {}),
		street, postalCode: postcode, ...(number ? { houseNumber: number } : {}),
	};
}
const hereId = (text) => `here:pds:place:250${token(`here ${text}`, 5, "0123456789bcdefghjkmnpqrstuvwxyz")}-${token(`here place ${text}`, 32)}`;
const hereHours = (category) => [{
	categories: [{ id: category }], text: ["mar-sam: 12:00 - 14:00, 19:15 - 22:00"], isOpen: true,
	structured: [{ start: "T120000", duration: "PT02H00M", recurrence: "FREQ:DAILY;BYDAY:TU,WE,TH,FR,SA" }, { start: "T191500", duration: "PT02H45M", recurrence: "FREQ:DAILY;BYDAY:TU,WE,TH,FR,SA" }],
}];

/** HERE's Geocoding and Search, `discover`. Its first website is the restaurant's page on a social network. */
function hereDiscover() {
	const p = nearby(RESTAURANT.plan, 6, -4);
	const door = nearby(RESTAURANT.plan, 5, -9);
	const food = [{ id: "100-1000-0000" }];
	return {
		items: [{
			title: RESTAURANT.name, id: hereId(RESTAURANT.name), language: "fr", ontologyId: "here:cm:ontology:restaurant", resultType: "place",
			address: hereAddress(RESTAURANT.name, RESTAURANT.number, RESTAURANT.street), position: { lat: p.lat, lng: p.lon }, access: [{ lat: door.lat, lng: door.lon }], distance: Math.round(quick(MIDDLE, p)),
			categories: [{ id: "100-1000-0000", name: "Restaurant", primary: true }, { id: "100-1000-0001", name: "Restaurant décontracté" }],
			foodTypes: [{ id: "102-000", name: "Française", primary: true }, { id: "800-075", name: "Fruits de mer" }],
			references: [{ supplier: { id: "core" }, id: token("here core", 10, "0123456789") }],
			contacts: [{ phone: [{ value: international(RESTAURANT.phone), categories: food }], www: [{ value: "https://www.facebook.com/profile.php?id=0", categories: food }, { value: `http://www.${RESTAURANT.site}`, categories: food }] }],
			openingHours: hereHours("100-1000-0000"),
			payment: { methods: [{ id: "cash", accepted: true }, { id: "mastercard", accepted: true }, { id: "visa", accepted: true }] },
		}],
	};
}

answer("here_discover", hereDiscover());

/** A place's address as TomTom writes it. */
const tomtomAddress = (number, street, town = TOWN, postcode = POSTCODE) => ({
	street, ...(number ? { houseNumber: number } : {}), ...(town === TOWN ? { neighborhood: QUARTER } : {}), postalCode: postcode, municipality: town, countrySecondarySubdivision: COUNTY, countrySubdivision: REGION,
	countrySubdivisionCodeIso: "FR-PS", country: COUNTRY, countryCodeIso2: "FR",
});
const tomtomId = (text) => token(`tomtom ${text}`, 22, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-");

/** TomTom's Orbis search, `discover`: the hours of the seven days to come, day by day. */
function tomtomDiscover() {
	const poi = (name, number, street, plan, east, north, more = {}) => {
		const p = nearby(plan, east, north);
		const id = tomtomId(name);
		return {
			type: "poi", id, title: name, subtitles: [`${number} ${street}`, `${POSTCODE} ${TOWN}`], position: { type: "Point", coordinates: [p.lon, p.lat] }, address: tomtomAddress(number, street),
			poiTypes: more.types ?? [{ id: "restaurant", groupId: "eat_and_drink", name: "Restaurant", role: "preferred" }, { id: "french_restaurant", parentId: "restaurant", groupId: "eat_and_drink", name: "Restaurant français", role: "alternative" }],
			...(more.contacts ? { contacts: [more.contacts] } : {}), ...(more.hours ? { openingHours: more.hours } : {}), distanceInMeters: round(quick(MIDDLE, p), 1),
			more: { operation: "getPlaceById", pathParameters: [{ parameter: "placeId", argument: id }] }, timeZones: [{ ianaId: "Europe/Paris", currentUTCOffsetSeconds: 3600 }],
		};
	};
	const hours = [];
	for (let i = 0; i < 7; i++) {
		const date = new Date(NOW + i * 86_400_000);
		if (!OPEN_DAYS.includes(date.getUTCDay())) continue;
		hours.push({ date: date.toISOString().slice(0, 10), timeRanges: SERVICES.map(([start, end]) => ({ start, end, utcOffsetSeconds: 3600 })) });
	}
	return {
		results: [
			poi(RESTAURANT.name, RESTAURANT.number, RESTAURANT.street, RESTAURANT.plan, -5, 3, { contacts: { type: "default", phones: [international(RESTAURANT.phone)], websites: [RESTAURANT.site] }, hours }),
			poi("Le Comptoir du Zénith", "41", "Boulevard du Zénith", [432, -52], 3, 2),
			poi("Comptoir à Crêpes", "8", "Rue de la Lune-Rousse", [128, 36], -2, 4, { types: [{ id: "creperie", parentId: "restaurant", groupId: "eat_and_drink", name: "Crêperie", role: "preferred" }] }),
		],
	};
}

answer("tomtom_discover", tomtomDiscover());

/** Esri's geocoder, `findAddressCandidates`: its lines end with the country's code, its phone numbers have brackets. */
function esriFind() {
	const candidate = (name, number, street, plan, east, north, type, more = {}) => {
		const p = nearby(plan, east, north);
		const line = `${number} ${street}`;
		const town = `${POSTCODE}, ${TOWN}, ${REGION}`;
		return {
			address: name, location: { x: p.lon, y: p.lat }, score: more.score ?? 100,
			attributes: {
				Loc_name: "World", Status: "M", Score: more.score ?? 100, Match_addr: name, LongLabel: `${name}, ${line}, ${town}, FRA`, ShortLabel: name, Addr_type: "POI", Type: type, PlaceName: name,
				Place_addr: `${line}, ${town}`, Phone: more.phone ? `+(33)-(${more.phone[0]})-${more.phone.slice(1)}` : "", URL: more.site ? `http://www.${more.site}` : "", Rank: 19,
				AddNum: number, StAddr: line, Nbrhd: QUARTER, District: "", City: TOWN, MetroArea: "", Subregion: COUNTY, Region: REGION, RegionAbbr: "", Territory: "", Postal: POSTCODE, PostalExt: "",
				Country: "FRA", CntryName: COUNTRY, LangCode: "FRE", Distance: round(quick(MIDDLE, p), 1), X: p.lon, Y: p.lat, DisplayX: p.lon, DisplayY: p.lat,
			},
			extent: { xmin: round(p.lon - 0.005, 5), ymin: round(p.lat - 0.005, 5), xmax: round(p.lon + 0.005, 5), ymax: round(p.lat + 0.005, 5) },
		};
	};
	return {
		spatialReference: { wkid: 4326, latestWkid: 4326 },
		candidates: [
			candidate(RESTAURANT.name, RESTAURANT.number, RESTAURANT.street, RESTAURANT.plan, 9, 7, "French Food", { phone: RESTAURANT.phone, site: RESTAURANT.site }),
			candidate("Le Comptoir du Zénith", "41", "Boulevard du Zénith", [432, -52], -4, 1, "Restaurant", { score: 91.4 }),
			candidate("Comptoir à Crêpes", "8", "Rue de la Lune-Rousse", [128, 36], 5, -3, "Fast Food", { score: 88.2 }),
		],
	};
}

answer("esri_find", esriFind());

// ----- The address at a point: the square in front of the church -----

const SQUARE = { number: "3", street: "Place des Éclipses", plan: [14, -22] };

/** Mapbox's Search Box API, `reverse`: the address, then everything it is in. */
function mapboxReverse() {
	const context = mapboxContext(SQUARE.number, SQUARE.street);
	const p = nearby(SQUARE.plan, 0, 0);
	const door = nearby(SQUARE.plan, -3, 5);
	const within = (...keys) => Object.fromEntries(Object.entries(context).filter(([key]) => keys.includes(key)));
	const area = (type, name, keys, half, more = {}) => ({
		type: "Feature", id: context[type === "place" || type === "neighborhood" || type === "postcode" || type === "region" || type === "country" ? type : "place"].id,
		geometry: { type: "Point", coordinates: [MIDDLE.lon, MIDDLE.lat] },
		properties: {
			mapbox_id: context[type].id, feature_type: type, full_address: [name, ...more.after ?? []].join(", "), name, name_preferred: name, coordinates: { longitude: MIDDLE.lon, latitude: MIDDLE.lat },
			...(more.after ? { place_formatted: more.after.join(", ") } : {}), bbox: [round(MIDDLE.lon - half, 5), round(MIDDLE.lat - half * 0.7, 5), round(MIDDLE.lon + half, 5), round(MIDDLE.lat + half * 0.7, 5)], context: within(...keys),
		},
	});
	return {
		type: "FeatureCollection",
		features: [
			{
				type: "Feature", id: context.address.id, geometry: { type: "Point", coordinates: [p.lon, p.lat] },
				properties: {
					mapbox_id: context.address.id, feature_type: "address", full_address: `${SQUARE.number} ${SQUARE.street}, ${POSTCODE} ${TOWN}, ${COUNTRY}`, name: `${SQUARE.number} ${SQUARE.street}`, name_preferred: `${SQUARE.number} ${SQUARE.street}`,
					coordinates: { longitude: p.lon, latitude: p.lat, accuracy: "rooftop", routable_points: [{ name: "default", latitude: door.lat, longitude: door.lon }] }, place_formatted: `${POSTCODE} ${TOWN}, ${COUNTRY}`, context,
				},
			},
			area("neighborhood", QUARTER, ["country", "region", "postcode", "place"], 0.006, { after: [`${POSTCODE} ${TOWN}`, COUNTRY] }),
			area("postcode", POSTCODE, ["country", "region", "place"], 0.02, { after: [TOWN, COUNTRY] }),
			area("place", TOWN, ["country", "region"], 0.03, { after: [COUNTRY] }),
			area("region", REGION, ["country"], 0.35, { after: [COUNTRY] }),
			area("country", COUNTRY, [], 6),
		],
	};
}

answer("mapbox_reverse", mapboxReverse());

/** HERE's `revgeocode`. */
function hereReverse() {
	const p = nearby(SQUARE.plan, 2, 1);
	const door = nearby(SQUARE.plan, -2, 6);
	const address = hereAddress(null, SQUARE.number, SQUARE.street);
	return {
		items: [{
			title: address.label, id: `here:af:streetsection:${token("here street", 27, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-.")}:${token("here house", 22, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")}`,
			resultType: "houseNumber", houseNumberType: "PA", address, position: { lat: p.lat, lng: p.lon }, access: [{ lat: door.lat, lng: door.lon }], distance: Math.round(quick(MIDDLE, p)),
			mapView: { west: round(p.lon - 0.0013, 5), south: round(p.lat - 0.0009, 5), east: round(p.lon + 0.0013, 5), north: round(p.lat + 0.0009, 5) },
		}],
	};
}

answer("here_reverse", hereReverse());

/** TomTom's Orbis `reverseGeocode`: the whole address is its title. */
function tomtomReverse() {
	const p = nearby(SQUARE.plan, -3, -2);
	const door = nearby(SQUARE.plan, -2, 6);
	return {
		results: [{
			type: "address", id: tomtomId("square"), title: `${SQUARE.number} ${SQUARE.street}, ${POSTCODE} ${TOWN}`, position: { type: "Point", coordinates: [p.lon, p.lat] }, address: tomtomAddress(SQUARE.number, SQUARE.street),
			accessPoints: [{ accessibleBy: ["pedestrian"], position: { type: "Point", coordinates: [door.lon, door.lat] }, preferredRouting: true }], distanceInMeters: round(quick(MIDDLE, p), 1),
		}],
	};
}

answer("tomtom_reverse", tomtomReverse());

/** Esri's `reverseGeocode`: it answers with the street, without the number. */
function esriReverse() {
	const p = nearby(SQUARE.plan, 6, 9);
	const town = `${POSTCODE}, ${TOWN}, ${REGION}`;
	return {
		address: {
			Match_addr: `${SQUARE.street}, ${town}`, LongLabel: `${SQUARE.street}, ${town}, FRA`, ShortLabel: SQUARE.street, Addr_type: "StreetName", Type: "", PlaceName: "", AddNum: "", Address: SQUARE.street,
			Block: "", Sector: "", Neighborhood: QUARTER, District: "", City: TOWN, MetroArea: "", Subregion: COUNTY, Region: REGION, RegionAbbr: "", Territory: "", Postal: POSTCODE, PostalExt: "", CntryName: COUNTRY, CountryCode: "FRA",
			X: p.lon, Y: p.lat, InputX: MIDDLE.lon, InputY: MIDDLE.lat, StrucType: "", StrucDet: "",
		},
		location: { x: p.lon, y: p.lat, spatialReference: { wkid: 4326, latestWkid: 4326 } },
	};
}

answer("esri_reverse", esriReverse());

// ----- Suggestions while typing: HERE -----

/**
 * HERE's `autosuggest` for the first letters of a name several places have: the snack bars of one house, in the town
 * and beyond, and the car park of one of them.
 */
function hereAutosuggest() {
	const fast = [{ id: "100-1000-0009", name: "Restauration rapide", primary: true }, { id: "100-1000-0000", name: "Restaurant" }];
	const typed = "croq";
	const item = (title, number, street, p, more = {}) => {
		const address = hereAddress(title, number, street, more.town ?? TOWN, more.postcode ?? POSTCODE);
		const out = {
			title, id: hereId(`${title} ${street}`), language: "fr", resultType: "place", address: { label: address.label }, position: { lat: p.lat, lng: p.lon }, access: [{ lat: round(p.lat - 0.00005, 5), lng: round(p.lon + 0.00004, 5) }],
			distance: Math.round(quick(MIDDLE, p)), categories: more.categories ?? fast, chains: [{ id: "24017", name: "Croq'Lune" }],
		};
		if (more.phone) out.contacts = [{ phone: [{ value: international(more.phone) }], www: [{ value: "https://www.croq-lune.example.org" }] }];
		if (more.hours) out.openingHours = [{ categories: [{ id: "100-1000-0009" }], text: ["lun-dim: 10:30 - 23:00"], isOpen: true, structured: [{ start: "T103000", duration: "PT12H30M", recurrence: "FREQ:DAILY;BYDAY:MO,TU,WE,TH,FR,SA,SU" }] }];
		if (more.drive) out.driveThrough = true;
		if (more.restricted) out.accessRestrictions = [{ categories: [{ id: "800-8500-0178" }], restricted: true }];
		out.highlights = { title: [{ start: 0, end: typed.length }], address: { label: [{ start: 0, end: typed.length }] } };
		return out;
	};
	const away = (x, y) => rounded(at(x, y), 5);
	return {
		items: [
			item("Croq'Lune", "5", "Quai des Syzygies", nearby([-120, -368], 0, 0), { phone: phone("0210"), hours: true }),
			item("Croq'Lune", "41", "Boulevard du Zénith", nearby([432, 300], 0, 0), { phone: phone("0211"), hours: true }),
			item("Croq'Lune - Parking", "41", "Boulevard du Zénith", nearby([452, 322], 0, 0), { categories: [{ id: "800-8500-0178", name: "Parking", primary: true }], restricted: true }),
			item("Croq'Lune", "2", "Boulevard du Zénith", nearby([440, 1150], 0, 0), { phone: phone("0212"), hours: true }),
			item("Croq'Lune Drive", "", "Route de l'Observatoire", away(2_300, 3_150), { phone: phone("0213"), hours: true, drive: true }),
			item("Croq'Lune", "17", "Avenue du Clair-Matin", away(-20_100, 7_090), { phone: phone("0214"), hours: true, town: "Clair-de-Terre", postcode: "96400" }),
			item("Croq'Lune Kiosque", "", "Allée des Noctiluques", nearby([150, 1180], 0, 0), { categories: [fast[0]] }),
			item("Croq'Lune", "9", "Rue des Aubes", away(-20_900, 7_470), { town: "Clair-de-Terre", postcode: "96400" }),
		],
		queryTerms: [],
	};
}

answer("here_autosuggest", hereAutosuggest());

// ----- The maps of the four services: what each calls things in its vector tiles -----

const UNITS = 4096;

/** The parts of a line, given in the units of a tile, that the tile holds: it is cut a little beyond the edges. */
function clipped(points, buffer = 64) {
	const [low, high] = [-buffer, UNITS + buffer];
	const parts = [];
	let part = [];
	const end = () => {
		if (part.length > 1) parts.push(part);
		part = [];
	};
	for (let i = 1; i < points.length; i++) {
		const [a, b] = [points[i - 1], points[i]];
		const [dx, dy] = [b[0] - a[0], b[1] - a[1]];
		let [from, to] = [0, 1];
		for (const [p, q] of [[-dx, a[0] - low], [dx, high - a[0]], [-dy, a[1] - low], [dy, high - a[1]]]) {
			if (p === 0) {
				if (q < 0) from = 2;
			} else if (p < 0) from = Math.max(from, q / p);
			else to = Math.min(to, q / p);
		}
		if (from > to) {
			end();
			continue;
		}
		const first = [Math.round(a[0] + from * dx), Math.round(a[1] + from * dy)];
		const last = [Math.round(a[0] + to * dx), Math.round(a[1] + to * dy)];
		if (from > 0) end();
		if (part.length === 0) part.push(first);
		if (last[0] !== part.at(-1)[0] || last[1] !== part.at(-1)[1]) part.push(last);
		if (to < 1) end();
	}
	end();
	return parts;
}

/** A point of the plan a little aside: no two services draw a thing at the same place. */
const aside = (plan, [east, north]) => plan.map(([x, y]) => [x + east, y + north]);

/** A line of the plan in the units of a tile, a point every few meters so that its bends show. */
function lineIn(id, plan, every = 9) {
	const out = [];
	for (let i = 1; i < plan.length; i++) for (const [x, y] of drawn(plan[i - 1], plan[i], every).slice(i > 1 ? 1 : 0)) out.push(inTile(id, spot(x, y)));
	return out;
}

/** A ring of the plan in the units of a tile, turning as the format wants an outer ring to: clockwise on the screen. */
function ringIn(id, plan) {
	const ring = plan.map(([x, y]) => inTile(id, spot(x, y)));
	let area = 0;
	for (let i = 0; i < ring.length; i++) area += ring[i][0] * ring[(i + 1) % ring.length][1] - ring[(i + 1) % ring.length][0] * ring[i][1];
	return area < 0 ? ring.reverse() : ring;
}

const box = (x0, y0, x1, y1) => [[x0, y0], [x1, y0], [x1, y1], [x0, y1]];
/** The whole of a tile and a little more, as an area that covers it is cut. */
const COVER = [[-64, -64], [UNITS + 64, -64], [UNITS + 64, UNITS + 64], [-64, UNITS + 64]];

/** The streets a tile holds, with the parts of each that are in it. */
function streetsIn(id, shift) {
	const out = [];
	for (const [name, kind, plan] of STREETS) {
		const parts = clipped(lineIn(id, aside(plan, shift)));
		if (parts.length > 0) out.push({ name, kind, parts });
	}
	return out;
}

/** How each draws a street a little off the others', and what it calls a kind of street. */
const SHIFT = { here: [0.6, -0.4], tomtom: [-0.8, 0.5], esri: [0.3, 0.9], mapbox: [-0.4, -0.7] };
const ROADS = {
	here: { main: ["major_road", "secondary"], street: ["minor_road", "residential"], walk: ["path", "pedestrian"], steps: ["path", "steps"] },
	tomtom: { main: ["secondary"], street: ["street"], walk: ["pedestrian"], steps: ["path", "steps"] },
	// The class of the label of a street: 2 a major road, 5 a minor one, 6 one for feet.
	esri: { main: 2, street: 5, walk: 6, steps: 6 },
	mapbox: { main: ["secondary", "secondary"], street: ["street", "residential"], walk: ["pedestrian", "pedestrian"], steps: ["path", "steps"] },
};

/**
 * What each calls a trade. HERE: `kind`, and `kind_detail` for a shop. TomTom: `group`, `category`, `primary_tag`. Esri,
 * whose places are Foursquare's: its layer, then the category from the widest word to the most precise. Mapbox: `class`,
 * `maki`, and the English category its Tilequery gives.
 */
const TRADES = {
	restaurant: [["restaurant"], ["eat_and_drink", "restaurant", "amn:restaurant"], ["Food and Drink place", "Dining and Drinking > Restaurant"], ["food_and_drink", "restaurant", "Restaurant"]],
	bistro: [["restaurant"], ["eat_and_drink", "restaurant", "amn:restaurant"], ["Food and Drink place", "Dining and Drinking > Restaurant > French Restaurant"], ["food_and_drink", "restaurant", "Restaurant"]],
	pizzeria: [["restaurant"], ["eat_and_drink", "restaurant", "amn:restaurant"], ["Food and Drink place", "Dining and Drinking > Restaurant > Pizzeria"], ["food_and_drink", "restaurant-pizza", "Pizza Restaurant"]],
	snack: [["fast_food"], ["eat_and_drink", "fast_food", "amn:fast_food"], ["Food and Drink place", "Dining and Drinking > Restaurant > Fast Food Restaurant"], ["food_and_drink", "fast-food", "Fast Food"]],
	creperie: [["restaurant"], ["eat_and_drink", "restaurant", "amn:restaurant"], ["Food and Drink place", "Dining and Drinking > Dessert Shop > Creperie"], ["food_and_drink", "restaurant", "Restaurant"]],
	ices: [["ice_cream"], ["eat_and_drink", "fast_food", "amn:ice_cream"], ["Food and Drink place", "Dining and Drinking > Dessert Shop"], ["food_and_drink", "confectionery", "Ice Cream"]],
	caterer: [["caterer"], ["shopping", "food_and_drinks_shop", "shp:deli"], ["Food and Drink place", "Business and Professional Services > Food and Beverage Service > Caterer"], ["food_and_drink_stores", "shop", "Deli"]],
	cafe: [["cafe"], ["eat_and_drink", "cafe", "amn:cafe"], ["Food and Drink place", "Dining and Drinking > Cafes, Coffee, and Tea Houses > Café"], ["food_and_drink", "cafe", "Cafe"]],
	coffee: [["coffee"], ["eat_and_drink", "coffee_shop", "amn:coffee_shop"], ["Food and Drink place", "Dining and Drinking > Cafes, Coffee, and Tea Houses > Coffee Shop"], ["food_and_drink", "cafe", "Coffee Shop"]],
	bar: [["bar"], ["eat_and_drink", "bar", "amn:bar"], ["Food and Drink place", "Dining and Drinking > Bar"], ["food_and_drink", "bar", "Bar"]],
	pub: [["pub"], ["eat_and_drink", "bar", "amn:pub"], ["Food and Drink place", "Dining and Drinking > Bar > Pub"], ["food_and_drink", "beer", "Pub"]],
	bakery: [["bakery"], ["shopping", "food_and_drinks_shop", "shp:bakery"], ["Food and Drink place", "Dining and Drinking > Bakery"], ["food_and_drink_stores", "bakery", "Bakery"]],
	pastry: [["bakery"], ["shopping", "food_and_drinks_shop", "shp:pastry"], ["Food and Drink place", "Dining and Drinking > Dessert Shop > Pastry Shop"], ["food_and_drink_stores", "bakery", "Pastry Shop"]],
	grocery: [["convenience"], ["shopping", "food_and_drinks_shop", "shp:convenience"], ["Shop or Service place", "Retail > Food and Beverage Retail > Grocery Store"], ["food_and_drink_stores", "grocery", "Grocery"]],
	greengrocer: [["greengrocer"], ["shopping", "food_and_drinks_shop", "shp:greengrocer"], ["Shop or Service place", "Retail > Food and Beverage Retail > Fruit and Vegetable Store"], ["food_and_drink_stores", "grocery", "Greengrocer"]],
	wine: [["shop", "wine"], ["shopping", "food_and_drinks_shop", "shp:wine"], ["Shop or Service place", "Retail > Food and Beverage Retail > Liquor Store"], ["food_and_drink_stores", "alcohol-shop", "Wine Shop"]],
	cheese: [["shop", "cheese"], ["shopping", "food_and_drinks_shop", "shp:cheese"], ["Shop or Service place", "Retail > Food and Beverage Retail > Cheese Store"], ["food_and_drink_stores", "shop", "Cheese Shop"]],
	chocolate: [["shop", "chocolate"], ["shopping", "food_and_drinks_shop", "shp:chocolate"], ["Shop or Service place", "Retail > Food and Beverage Retail > Chocolate Store"], ["food_and_drink_stores", "confectionery", "Chocolate Shop"]],
	pharmacy: [["pharmacy"], ["healthcare", "pharmacy", "amn:pharmacy"], ["Medical place", "Retail > Drugstore"], ["medical", "pharmacy", "Pharmacy"]],
	clothes: [["shop", "clothes"], ["shopping", "shop_or_store", "shp:clothes"], ["Shop or Service place", "Retail > Fashion Retail > Clothing Store"], ["store_like", "clothing-store", "Clothing Store"]],
	shoes: [["shop", "shoes"], ["shopping", "shop_or_store", "shp:shoes"], ["Shop or Service place", "Retail > Fashion Retail > Shoe Store"], ["store_like", "shoe", "Shoe Store"]],
	books: [["shop", "books"], ["shopping", "shop_or_store", "shp:books"], ["Shop or Service place", "Retail > Bookstore"], ["store_like", "shop", "Bookstore"]],
	florist: [["florist"], ["shopping", "shop_or_store", "shp:florist"], ["Shop or Service place", "Retail > Flower Store"], ["store_like", "shop", "Florist"]],
	optician: [["shop", "optician"], ["shopping", "shop_or_store", "shp:optician"], ["Shop or Service place", "Retail > Eyecare Store"], ["store_like", "optician", "Optician"]],
	jewelry: [["shop", "jewelry"], ["shopping", "shop_or_store", "shp:jewelry"], ["Shop or Service place", "Retail > Fashion Retail > Jewelry Store"], ["store_like", "jewelry-store", "Jewelry Store"]],
	toys: [["toys"], ["shopping", "shop_or_store", "shp:toys"], ["Shop or Service place", "Retail > Toy Store"], ["store_like", "shop", "Toy Store"]],
	hairdresser: [["hairdresser"], ["shopping", "personal_care_service", "shp:hairdresser"], ["Shop or Service place", "Business and Professional Services > Health and Beauty Service > Hair Salon"], ["commercial_services", "shop", "Hairdresser"]],
	beauty: [["beauty"], ["shopping", "personal_care_service", "shp:beauty"], ["Shop or Service place", "Business and Professional Services > Health and Beauty Service > Beauty Salon"], ["commercial_services", "shop", "Beauty Salon"]],
	laundry: [["laundry"], ["shopping", "consumer_service", "shp:laundry"], ["Shop or Service place", "Business and Professional Services > Laundry Service > Laundromat"], ["commercial_services", "laundry", "Laundry"]],
	bank: [["bank"], ["finance", "bank", "amn:bank"], ["Shop or Service place", "Business and Professional Services > Financial Service > Banking and Finance > Bank"], ["commercial_services", "bank", "Bank"]],
	estate: [["estate_agent"], ["shopping", "consumer_service", "off:estate_agent"], ["Shop or Service place", "Business and Professional Services > Real Estate Service > Real Estate Agency"], ["commercial_services", "marker", "Estate Agent"]],
	insurance: [["insurance"], ["finance", "consumer_service", "off:insurance"], ["Shop or Service place", "Business and Professional Services > Insurance Agency"], ["commercial_services", "marker", "Insurance"]],
	hotel: [["hotel"], ["lodging", "hotel", "trs:hotel"], ["Lodging place", "Travel and Transportation > Lodging > Hotel"], ["lodging", "lodging", "Hotel"]],
	gallery: [["arts_centre"], ["leisure", "tourist_attraction", "trs:gallery"], ["Arts and Entertainment place", "Arts and Entertainment > Art Gallery"], ["arts_and_entertainment", "art-gallery", "Art Gallery"]],
	museum: [["museum"], ["leisure", "tourist_attraction", "trs:museum"], ["Arts and Entertainment place", "Arts and Entertainment > Museum"], ["arts_and_entertainment", "museum", "Museum"]],
	theatre: [["theatre"], ["leisure", "tourist_attraction", "amn:theatre"], ["Arts and Entertainment place", "Arts and Entertainment > Performing Arts Venue > Theater"], ["arts_and_entertainment", "theatre", "Theatre"]],
	cinema: [["cinema"], ["leisure", "cinema", "amn:cinema"], ["Arts and Entertainment place", "Arts and Entertainment > Movie Theater"], ["arts_and_entertainment", "cinema", "Cinema"]],
	fitness: [["fitness"], ["sport", "fitness_center", "lsr:fitness_centre"], ["Sport place", "Sports and Recreation > Gym and Studio > Gym"], ["sport_and_leisure", "fitness-centre", "Fitness Centre"]],
	doctor: [["therapist"], ["healthcare", "clinic", "amn:clinic"], ["Medical place", "Health and Medicine > Physician > Doctor's Office"], ["medical", "doctor", "Doctor"]],
	vet: [["veterinary"], ["healthcare", "clinic", "amn:veterinary"], ["Medical place", "Health and Medicine > Veterinarian"], ["medical", "veterinary", "Veterinarian"]],
	school: [["school"], ["education", "school_or_kindergarten", "amn:school"], ["Education place", "Community and Government > Education > Primary and Secondary School > Elementary School"], ["education", "school", "School"]],
	post: [["post_office"], ["public", "post_office", "amn:post_office"], ["Government or Public Facility place", "Community and Government > Government Building > Post Office"], ["public_facilities", "post", "Post Office"]],
	townhall: [["townhall"], ["public", "government_office", "amn:townhall"], ["Government or Public Facility place", "Community and Government > Government Building > City Hall"], ["public_facilities", "town-hall", "Town Hall"]],
	church: [["place_of_worship"], ["religion", "religious_site", "amn:place_of_worship"], ["Religion place", "Community and Government > Spiritual Center > Church"], ["religion", "religious-christian", "Church"]],
	parking: [["parking"], ["transport", "parking", "amn:parking"], ["Transportation place", "Travel and Transportation > Parking"], ["motorist", "parking", "Parking"]],
	hire: [["car_rental"], ["transport", "car_rental", "amn:car_rental"], ["Transportation place", "Travel and Transportation > Transport Hub > Rental Car Location"], ["motorist", "marker", "Car Rental"]],
	tram: [["station"], ["transport", "public_transport_platform", "ptr:platform"], ["Transportation place", "Travel and Transportation > Transport Hub > Tram Station"], null],
	stand: [["bicycle_parking"], ["transport", "bicycle_rental", "amn:bicycle_rental"], null, ["sport_and_leisure", "bicycle", "Bicycle Parking"]],
	board: [["information"], null, null, ["visitor_amenities", "marker", "Information Board"]],
};

/** How many of Mapbox's places may be more important than one of this trade: `filterrank`, 1 for what everyone looks for. */
const RANK = { pharmacy: 1, church: 1, theatre: 1, museum: 1, cinema: 2, hotel: 2, bank: 2, bakery: 2, post: 2, townhall: 1, restaurant: 3, bistro: 3, cafe: 3, bar: 3 };

/** A number that stays the same for a text: which of two ways, how far aside. */
const chance = (text) => dice(Number.parseInt(token(text, 7), 16))();

/** The places of a tile, one service's: `known` holds what it knows, each `{ name, trade, at }`, `at` a position. */
const TILE_PLACES = {
	here(id, known) {
		return known.map(({ name, trade, at: p, more }) => {
			const [kind, detail] = TRADES[trade][0];
			return { shape: POINT, parts: [inTile(id, p)], properties: { kind, kind_detail: detail, name, min_zoom: 17 - Math.floor(chance(`zoom ${name}`) * 3), ...more } };
		});
	},
	tomtom(id, known) {
		return known.map(({ name, trade, at: p, more }, i) => {
			const [group, category, tag] = TRADES[trade][1];
			return {
				id: 1 + i, shape: POINT, parts: [inTile(id, p)],
				properties: { id: tomtomId(`tile ${name} ${i}`), name, group, category, primary_tag: tag, display_class: 1 + Math.floor(chance(`class ${name}`) * 3), priority: 10 + Math.floor(chance(`priority ${name}`) * 80), ...more },
			};
		});
	},
	/** Esri's are a layer for each family of places. [detailed] is its map of places, which says the category of each. */
	esri(id, known, detailed) {
		const layers = new Map();
		for (const { name, trade, at: p } of known) {
			const [layer, labels] = TRADES[trade][2];
			if (!layers.has(layer)) layers.set(layer, []);
			const more = detailed ? { category_ids: `${10 + [...layer].length}${String(100 + [...labels].length).slice(-3)}`, category_labels: labels, esri_place_id: token(`esri ${name}`, 32) } : {};
			layers.get(layer).push({ shape: POINT, parts: [inTile(id, p)], properties: { SelectionPriority: 1 + Math.floor(chance(`priority ${name}`) * 4), _minzoom: 160, _name: name, _symbol: 1 + ([...labels].length * 7) % 97, ...more } });
		}
		return [...layers].sort(([a], [b]) => (a < b ? -1 : 1));
	},
	mapbox(id, known) {
		return known.map(({ name, trade, at: p, rank }, i) => {
			const [group, maki] = TRADES[trade][3];
			return {
				id: 1 + i, shape: POINT, parts: [inTile(id, p)],
				properties: { class: group, filterrank: rank ?? RANK[trade] ?? 3 + Math.floor(chance(`rank ${name}`) * 3), iso_3166_1: "FR", iso_3166_2: "FR-PS", maki, name, name_script: "Latin", sizerank: 16 },
			};
		});
	},
};

/** A position a few meters aside, as one service has a place that another puts elsewhere in its building. */
const moved = (p, east, north) => rounded({ lat: p.lat + north / METERS_PER_DEGREE, lon: p.lon + east / EAST }, 7);
const nudged = (p, text) => moved(p, chance(`east ${text}`) * 8 - 4, chance(`north ${text}`) * 8 - 4);

/** What a service knows of a list of places: those it has, under the name it gives each, where it puts it. */
function knownBy(service, places) {
	const out = [];
	for (const place of places) {
		const name = place[service];
		if (!name) continue;
		const written = name === true ? place.name : name;
		out.push({ name: written, trade: place.trade, at: place[`${service}At`] ?? nudged(place.at, `${service} ${place.name}`), rank: place.rank, more: place[`${service}More`] });
	}
	return out;
}

// ----- What is at a point: under the church, by Mapbox's Tilequery and by the tiles of the three others -----

const CHURCH = {
	name: "Collégiale Sainte-Lune",
	plan: [[-24, -11], [4, -11], [4, -19], [16, -19], [16, -11], [26, -11], [26, 11], [16, 11], [16, 19], [4, 19], [4, 11], [-24, 11]],
	tower: box(-34, -6, -24, 6),
};
const GARDEN = { name: "Jardin du Cloître", plan: box(-22, 12, 2, 24) };
/** A stream that was covered long ago: it runs under the street. */
const STREAM = { name: "Ruisseau du Crépuscule", plan: [[-62, -110], [-44, 0], [-20, 110]] };
/** The rows of houses around the square. */
const ROWS = [[-50, 36, 12, 58], [-50, -62, 45, -38], [-88, -24, -63, 22], [58, -22, 86, 20]];
const STAND = "Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q";

/** The houses of a row: lots of 7 to 13 meters, a few floors each. */
function houses(seed, [x0, y0, x1, y1]) {
	const next = dice(seed);
	const out = [];
	const wide = x1 - x0 >= y1 - y0;
	const end = wide ? x1 : y1;
	let from = wide ? x0 : y0;
	while (end - from > 6) {
		const to = end - from < 20 ? end : from + 7 + Math.floor(next() * 7);
		out.push({ plan: wide ? box(from, y0, to, y1) : box(x0, from, x1, to), height: 9 + Math.floor(next() * 4) * 3 });
		from = to;
	}
	return out;
}
const HOUSES = ROWS.flatMap((row, i) => houses(41 + i, row));

/**
 * What stands around the square, and who knows it: `true` for the name as it is, a text for a service's own writing of
 * it. TomTom has the bakery twice, and Mapbox a stand for bicycles under the code of its operator.
 */
const SQUARE_PLACES = [
	{ name: CHURCH.name, trade: "church", plan: [0, 2], here: true, tomtom: true, mapbox: true, rank: 1, tomtomMore: { is_landmark: true } },
	{ name: "Café de l'Éclipse", trade: "cafe", plan: [-30, -42], here: true, tomtom: "Cafe de l'Eclipse", mapbox: true, esri: true },
	{ name: "Boulangerie du Parvis", trade: "bakery", plan: [28, -44], here: true, tomtom: true, mapbox: true, esri: true },
	{ name: "Boulangerie Du Parvis", trade: "cafe", plan: [33, -43], tomtom: true },
	{ name: "La Table de Séléné", trade: "bistro", plan: [64, -10], here: true, tomtom: true, esri: true },
	{ name: "Crêperie du Halo", trade: "creperie", plan: [46, 64], here: true },
	{ name: "Librairie des Astres", trade: "books", plan: [-70, 20], here: true, tomtom: true, esri: true },
	{ name: "Pharmacie de la Collégiale", trade: "pharmacy", plan: [-68, -50], here: true, tomtom: "Pharmacie De La Collegiale" },
	{ name: "Hôtel de l'Astrolabe", trade: "hotel", plan: [72, 46], here: true, tomtom: "Hotel de l'Astrolabe", esri: true },
	{ name: "Musée du Cadran", trade: "museum", plan: [58, -72], here: true, tomtom: true },
	{ name: "Le Sextant", trade: "bar", plan: [-82, 58], here: true, tomtom: true },
	{ name: "Épicerie du Port", trade: "grocery", plan: [-24, 72], here: true, tomtom: "Epicerie du Port" },
	{ name: "Crédit des Marées", trade: "bank", plan: [84, -38], here: true, tomtom: true },
	{ name: "Cinéma Le Zodiaque", trade: "cinema", plan: [-94, -18], here: true, tomtom: "Le Zodiaque" },
	{ name: "Pizzeria Solstice", trade: "pizzeria", plan: [10, 82], tomtom: true },
	{ name: "Chocolaterie des Perséides", trade: "chocolate", plan: [-8, 46], here: true, tomtom: true },
	{ name: "Fleurs de Minuit", trade: "florist", plan: [-60, 44], here: true, tomtom: true },
	{ name: "Coiffure Clair de Lune", trade: "hairdresser", plan: [40, -68], here: true, tomtom: true },
	{ name: "Mairie de Sainte-Lune", trade: "townhall", plan: [-88, -60], here: true, tomtom: true },
	{ name: "Bureau de poste des Éclipses", trade: "post", plan: [88, 20], here: true, tomtom: true },
	{ name: "Studio L'Orbite", trade: "fitness", plan: [-40, 92], tomtom: true },
	{ name: "Galerie Nocturne", trade: "gallery", plan: [20, -88], here: true },
	{ name: "École des Sélénites", trade: "school", plan: [-92, 90], tomtom: true },
	{ name: "Parking des Éclipses", trade: "parking", plan: [-62, -84], here: true, tomtom: true },
	{ name: "Éclipses", trade: "tram", plan: [-55, 0], here: true, tomtom: true, hereMore: { is_tram: true }, tomtomMore: { modality: "tram" } },
	{ name: "Plan du Vieux-Port", trade: "board", plan: [-12, -34], here: true, mapbox: true },
	{ name: STAND, trade: "stand", plan: [30, 22], mapbox: true, tomtom: "saintelune_parking_Arceau_20417_zidSIL01K4Q" },
].map((place) => ({ ...place, at: spot(...place.plan) }));

/** HERE's tile of zoom 17 under the church: buildings and the points of their numbers, roads, places. */
function hereSquare() {
	const id = tileOf(MIDDLE, 17);
	const streets = streetsIn(id, SHIFT.here);
	const roads = (labels) => streets.map(({ name, kind, parts }) => ({
		shape: LINE, parts,
		properties: labels ? { kind: ROADS.here[kind][0], kind_detail: ROADS.here[kind][1], name } : { kind: ROADS.here[kind][0], kind_detail: ROADS.here[kind][1], min_zoom: 12, name, pedestrian_zone: kind === "walk" ? true : undefined, sort_rank: kind === "main" ? 360 : 354 },
	}));
	return tile([
		["buildings", [
			{ shape: POLYGON, parts: [ringIn(id, aside(CHURCH.plan, SHIFT.here))], properties: { has_landmark: true, height: single(21.5), kind: "building", kind_detail: "church", name: CHURCH.name, "name:fr": CHURCH.name, sort_rank: 475 } },
			{ shape: POLYGON, parts: [ringIn(id, aside(CHURCH.tower, SHIFT.here))], properties: { height: single(38), kind: "building_part", sort_rank: 475 } },
			...HOUSES.map(({ plan, height }) => ({ shape: POLYGON, parts: [ringIn(id, aside(plan, SHIFT.here))], properties: { height: single(height), kind: "building", layer: 0, sort_rank: 475 } })),
			// The numbers of the houses are points of the same layer.
			...HOUSES.map(({ plan }, i) => ({ shape: POINT, parts: [inTile(id, spot((plan[0][0] + plan[2][0]) / 2, (plan[0][1] + plan[2][1]) / 2))], properties: { addr_housenumber: String(1 + i), kind: "address" } })),
		]],
		["landuse", [
			{ shape: POLYGON, parts: [COVER], properties: { area: 2_184_650, kind: "urban", min_zoom: single(17), sort_rank: 32 } },
			// Where only the cleaner cars may drive: a rule of the road, drawn as an area.
			{ shape: POLYGON, parts: [COVER], properties: { kind: "low_emission_zone", kind_detail: "environmental", min_zoom: single(17), sort_rank: 40 } },
			{ shape: POLYGON, parts: [ringIn(id, aside(GARDEN.plan, SHIFT.here))], properties: { area: 288, kind: "garden", name: GARDEN.name, "name:fr": GARDEN.name, min_zoom: single(17), sort_rank: 46 } },
		]],
		["pois", [...TILE_PLACES.here(id, knownBy("here", SQUARE_PLACES)), { shape: POINT, parts: [inTile(id, spot(-55, -30))], properties: { has_traffic_lights: true, kind: "traffic_signals", min_zoom: 18 } }]],
		["road_labels", roads(true)],
		["roads", roads(false)],
		["water", [{ shape: LINE, parts: clipped(lineIn(id, aside(STREAM.plan, SHIFT.here))), properties: { is_tunnel: true, kind: "stream", min_zoom: 14, name: STREAM.name, sort_rank: 201 } }]],
	]);
}

tiles("here", hereSquare());

/** TomTom's tile of zoom 17 there: its features have numbers, and its buildings no names. */
function tomtomSquare() {
	const id = tileOf(MIDDLE, 17);
	const numbered = (features) => features.map((f, i) => ({ id: 1 + i, ...f }));
	return tile([
		["buildings", numbered([
			{ shape: POLYGON, parts: [ringIn(id, aside(CHURCH.plan, SHIFT.tomtom))], properties: { group: "religion", has_landmark: true, has_part: true, height: single(23) } },
			{ shape: POLYGON, parts: [ringIn(id, aside(CHURCH.tower, SHIFT.tomtom))], properties: { height: single(37.5), part: true } },
			...HOUSES.map(({ plan, height }) => ({ shape: POLYGON, parts: [ringIn(id, aside(plan, SHIFT.tomtom))], properties: { height: single(height + 0.5) } })),
		])],
		["built_up_areas", numbered([{ shape: POLYGON, parts: [COVER], properties: { category: "built_up_area" } }])],
		["land_cover", numbered([{ shape: POLYGON, parts: [ringIn(id, aside(GARDEN.plan, SHIFT.tomtom))], properties: { category: "grassland", display_class: 1, primary_tag: "lsr:garden", subcategory: "managed" } }])],
		["land_use", numbered([
			{ shape: POLYGON, parts: [COVER], properties: { category: "urban", display_class: 1, group: "artificial", primary_tag: "lds:residential" } },
			{ shape: POLYGON, parts: [ringIn(id, box(-38, -23, 30, 23))], properties: { category: "urban", display_class: 2, group: "religion", primary_tag: "amn:place_of_worship" } },
		])],
		["roads_areas", numbered([{ shape: POLYGON, parts: [ringIn(id, box(-55, -30, 50, 28))], properties: { category: "pedestrian", display_class: 1 } }])],
		["places", numbered([{ shape: POINT, parts: [inTile(id, spot(-35, 88))], properties: { category: "settlement", display_class: 5, id: tomtomId("quarter"), name: QUARTER, subcategory: "hamlet" } }])],
		["poi", TILE_PLACES.tomtom(id, knownBy("tomtom", SQUARE_PLACES))],
		["roads", streetsIn(id, SHIFT.tomtom).map(({ name, kind, parts }) => ({
			shape: LINE, parts,
			properties: { category: ROADS.tomtom[kind][0], display_class: kind === "main" ? 2 : 1, name: name.replace("Cadran-Solaire", "Cadran Solaire"), subcategory: ROADS.tomtom[kind][1] },
		}))],
		["transit", [{ shape: LINE, parts: clipped(lineIn(id, [[-55, -120], [-55, 120]])), properties: { category: "railway", reference_number: "T1", subcategory: "tram" } }]],
		["water_lines", [{ shape: LINE, parts: clipped(lineIn(id, aside(STREAM.plan, SHIFT.tomtom))), properties: { category: "stream", display_class: 1, label_display_class: 1, name: STREAM.name, tunnel: true } }]],
	]);
}

tiles("tomtom", tomtomSquare());

/** Esri's tile of zoom 16 there: a layer for each thing, the names of the streets as lines of their own, and no heights. */
function esriSquare() {
	const id = tileOf(MIDDLE, 16);
	const streets = streetsIn(id, SHIFT.esri);
	const town = Object.fromEntries(["global", "local", "fr", "en", "de", "es", "it", "nl", "pt_p"].map((language) => [`_name_${language}`, TOWN]));
	return tile([
		...TILE_PLACES.esri(id, knownBy("esri", SQUARE_PLACES), false),
		["City large scale", [{ shape: POINT, parts: [inTile(id, spot(20, 140))], properties: { Alt_ID: 96100, SelectionPriority: 2, _label_class: 5, _minzoom: 140, ...town } }]],
		["Road/label", [
			// The square is written as on a street sign; a class the reader does not know is one more road.
			...streets.map(({ name, kind, parts }) => ({ shape: LINE, parts, properties: { DirTravel: "B", Viz: 3, _label_class: ROADS.esri[kind], _name: name.replace("Place ", "Pl. ") } })),
			{ shape: LINE, parts: clipped(lineIn(id, [[-150, -120], [-150, -30]])), properties: { DirTravel: "B", Viz: 5, _label_class: 85, _name: "Impasse du Fanal" } },
		]],
		["Road", streets.map(({ kind, parts }) => ({ shape: LINE, parts, properties: { DirTravel: "B", Viz: 3, _symbol: kind === "main" ? 3 : kind === "street" ? 7 : 9 } }))],
		["Building", [CHURCH.plan, CHURCH.tower, ...HOUSES.map((house) => house.plan)].map((plan, i) => ({ shape: POLYGON, parts: [ringIn(id, aside(plan, SHIFT.esri))], properties: { _minzoom: 170, _symbol: i === 0 ? 6 : 1 } }))],
		["Park or farming/label", [{ shape: POINT, parts: [inTile(id, spot(-10, 18))], properties: { _label_class: 0, _minzoom: 0, _name_global: GARDEN.name, _name_local: GARDEN.name } }]],
		["Park or farming", [{ shape: POLYGON, parts: [ringIn(id, aside(GARDEN.plan, SHIFT.esri))], properties: {} }]],
		["Land", [{ shape: POLYGON, parts: [COVER], properties: { _symbol: 0 } }]],
	]);
}

tiles("esri", esriSquare());

/** The point of a line of the plan nearest to the church. */
function nearestOf(plan) {
	let best = null;
	for (let i = 1; i < plan.length; i++) {
		const [a, b] = [plan[i - 1], plan[i]];
		const [dx, dy] = [b[0] - a[0], b[1] - a[1]];
		const t = Math.min(1, Math.max(0, -(a[0] * dx + a[1] * dy) / (dx * dx + dy * dy)));
		const p = [a[0] + t * dx, a[1] + t * dy];
		if (!best || Math.hypot(...p) < Math.hypot(...best)) best = p;
	}
	return best;
}

/**
 * Mapbox's Tilequery at the church, 60 m around, of its streets and of its terrain: each feature as the point of it
 * nearest to the one asked, with how far that is. The areas the point is in are at no distance, and are the point.
 */
function tilequery() {
	const here = { type: "Point", coordinates: [MIDDLE.lon, MIDDLE.lat] };
	const country = { iso_3166_1: "FR", iso_3166_2: "FR-PS" };
	const found = [];
	const add = (layer, geometry, plan, properties) => {
		const p = plan ? rounded(spot(...plan), 5) : MIDDLE;
		const distance = plan ? round(quick(MIDDLE, p), 1) : 0;
		if (distance <= 60) found.push({ type: "Feature", geometry: plan ? { type: "Point", coordinates: [p.lon, p.lat] } : here, properties: { ...properties, tilequery: { distance, geometry, layer } } });
	};
	add("building", "polygon", null, { extrude: "true", height: 22, ...country, min_height: 0, type: "church", underground: "false" });
	for (const [ele, index] of [[10, 1], [20, 2], [30, 1], [40, 2]]) add("contour", "polygon", null, { ele, index });
	add("contour", "polygon", [38, -27], { ele: 50, index: 5 });
	add("landuse", "polygon", nearestOf([...aside(GARDEN.plan, SHIFT.mapbox), aside(GARDEN.plan, SHIFT.mapbox)[0]]), { class: "park", type: "garden" });
	add("structure", "linestring", nearestOf(aside([GARDEN.plan[0], GARDEN.plan[1]], [0, -0.5])), { class: "hedge", type: "hedge" });
	add("waterway", "linestring", nearestOf(aside(STREAM.plan, SHIFT.mapbox)), { class: "stream", ...country, name: STREAM.name, type: "stream" });
	for (const [name, kind, plan] of STREETS) {
		const [group, type] = ROADS.mapbox[kind];
		add("road", "linestring", nearestOf(aside(plan, SHIFT.mapbox)), { class: group, ...country, len: Math.round(lengthOf(plan.map(([x, y]) => spot(x, y)))), name, oneway: "false", structure: "none", surface: "paved", type });
	}
	for (const { name, trade, at: p, rank } of knownBy("mapbox", SQUARE_PLACES)) {
		const [group, maki, category] = TRADES[trade][3];
		const q = rounded(p, 5);
		const distance = round(quick(MIDDLE, q), 1);
		if (distance <= 60) found.push({ type: "Feature", geometry: { type: "Point", coordinates: [q.lon, q.lat] }, properties: { category_en: category, class: group, filterrank: rank ?? RANK[trade] ?? 3, ...country, maki, name, sizerank: 16, type: category, tilequery: { distance, geometry: "point", layer: "poi_label" } } });
	}
	add("transit_stop_label", "point", [-54, 2], { filterrank: 1, ...country, maki: "rail-light", mode: "tram", name: "Éclipses", network: "rail-light", stop_type: "stop" });
	found.sort((a, b) => a.properties.tilequery.distance - b.properties.tilequery.distance);
	return { type: "FeatureCollection", features: found.map((feature, i) => ({ id: 1 + i, ...feature })) };
}

answer("tilequery", tilequery());

// ----- The places of a street: the tiles of zoom 16 of the four services, each with what it knows -----

/** What a business of the town is named after. */
const NAMESAKES = [
	"de l'Aurore", "du Crépuscule", "du Solstice", "de l'Équinoxe", "de la Comète", "de l'Astrolabe", "du Sextant", "de la Boussole", "du Gnomon", "du Périgée", "de l'Apogée", "de la Nébuleuse",
	"de la Galaxie", "des Pléiades", "d'Andromède", "de Persée", "de la Lyre", "du Cygne", "du Dauphin", "de la Licorne", "du Phénix", "de l'Hydre", "du Verseau", "du Capricorne", "du Sagittaire",
	"du Scorpion", "du Bélier", "des Gémeaux", "d'Orion", "de Pégase", "du Centaure", "du Dragon", "de l'Aigle", "de la Colombe", "du Phare", "de la Vigie", "de l'Amarre", "de l'Écluse", "de l'Estran",
	"du Jusant", "du Ressac", "des Embruns", "de la Misaine", "de l'Artimon", "du Hunier", "de la Carène", "de l'Étrave", "du Mouillage", "du Cabestan", "du Gouvernail", "de la Dérive", "du Beaupré",
	"de la Hune", "de la Sonde", "du Compas", "de la Rose des Vents", "du Septentrion", "du Ponant", "du Levant", "du Noroît", "du Suroît", "des Alizés", "de l'Aquilon", "du Zéphyr", "de la Bourrasque",
	"de l'Embellie", "de la Risée", "du Grain", "de l'Ondée", "du Brouillard", "de la Rosée", "du Givre", "de l'Arc-en-Ciel", "du Tonnerre", "de la Canicule", "de la Banquise", "du Méandre", "de la Source",
	"du Gué", "de l'Étiage", "de la Crue", "du Bief", "du Déversoir", "de la Berge", "du Chenal", "de la Passe", "du Ponton", "de l'Appontement", "de la Cale", "du Môle", "de la Jetée", "de la Darse",
];

/** The word a business of each trade puts before it. */
const SIGNS = {
	restaurant: ["Auberge", "Restaurant", "Rôtisserie"], bistro: ["Bistrot", "Brasserie"], pizzeria: ["Pizzeria"], snack: ["Snack", "Sandwicherie"], creperie: ["Crêperie"], ices: ["Glacier"], caterer: ["Traiteur"],
	cafe: ["Café"], coffee: ["Torréfaction"], bar: ["Bar", "Taverne"], pub: ["Pub"], bakery: ["Boulangerie", "Fournil"], pastry: ["Pâtisserie"], grocery: ["Épicerie", "Supérette"], greengrocer: ["Primeur"],
	wine: ["Cave", "Cellier"], cheese: ["Fromagerie"], chocolate: ["Chocolaterie"], pharmacy: ["Pharmacie"], clothes: ["Boutique", "Atelier", "Dressing", "Vestiaire", "Friperie"], shoes: ["Chaussures", "Cordonnerie"],
	books: ["Librairie", "Bouquinerie"], florist: ["Fleuriste"], optician: ["Optique", "Lunetterie"], jewelry: ["Bijouterie", "Horlogerie"], toys: ["Jouets"], hairdresser: ["Coiffure", "Salon"], beauty: ["Institut"],
	laundry: ["Laverie"], bank: ["Crédit", "Caisse"], estate: ["Agence", "Immobilier"], insurance: ["Assurances"], hotel: ["Hôtel"], gallery: ["Galerie"], museum: ["Musée"], cinema: ["Cinéma"], fitness: ["Gymnase"],
	doctor: ["Cabinet"], vet: ["Vétérinaire"], school: ["École"], post: ["Poste"],
};

/** A name as someone without the accents of French on their keyboard types it. */
const plain = (name) => name.normalize("NFD").replace(/\p{M}+/gu, "");
/** A name as a form that capitalizes every word writes it. */
const titled = (name) => name.replace(/ (de la|de l'|du|des|de|d') ?/g, (small) => small.replace(/\b[a-z]/g, (letter) => letter.toUpperCase()));

/**
 * The places along the streets of a tile, each known to some of the four services, which do not write its name alike
 * nor put it at the same door. [fixed] are those the tests look for; [trades] is what the street is made of; no place
 * of Mapbox's map is drawn where [unknown] says so.
 */
function placesAlong(seed, id, streets, fixed, trades, count, unknown) {
	const next = dice(seed);
	const pick = (list) => list[Math.floor(next() * list.length)];
	const lots = [];
	for (const [from, to] of streets) {
		const length = Math.hypot(to[0] - from[0], to[1] - from[1]);
		const [ux, uy] = [(to[0] - from[0]) / length, (to[1] - from[1]) / length];
		for (let along = 8; along < length - 8; along += 13) for (const side of [-9, 9]) lots.push([from[0] + ux * along - uy * side, from[1] + uy * along + ux * side]);
	}
	const inside = (plan) => {
		const t = tileOf(spot(...plan), id.z);
		return t.x === id.x && t.y === id.y;
	};
	const free = lots.filter((lot) => inside(lot) && fixed.every((place) => Math.hypot(lot[0] - place.plan[0], lot[1] - place.plan[1]) > 11));
	for (let i = free.length - 1; i > 0; i--) {
		const j = Math.floor(next() * (i + 1));
		[free[i], free[j]] = [free[j], free[i]];
	}
	const namesakes = [...NAMESAKES];
	for (let i = namesakes.length - 1; i > 0; i--) {
		const j = Math.floor(next() * (i + 1));
		[namesakes[i], namesakes[j]] = [namesakes[j], namesakes[i]];
	}
	const out = fixed.map((place) => ({ ...place, at: place.at ?? spot(...place.plan) }));
	for (let i = 0; i < count; i++) {
		const trade = pick(trades);
		const name = `${pick(SIGNS[trade])} ${namesakes[i]}`;
		const place = { name, trade, plan: free[i], at: spot(...free[i]) };
		if (next() < 0.5) place.here = true;
		if (next() < 0.55) place.tomtom = pick([name, name, plain(name), titled(name)]);
		if (next() < 0.8 || !(place.here || place.tomtom)) place.esri = pick([name, name, name, plain(name)]);
		if (next() < 0.6 && !unknown(free[i])) place.mapbox = true;
		out.push(place);
	}
	return out;
}

/** The four tiles of a street, under [name]: HERE's and TomTom's with their roads, Esri's map of places, Mapbox's places. */
function streetTiles(name, id, places) {
	const roads = (service) => streetsIn(id, SHIFT[service]);
	tiles(`${name}-here`, tile([
		["landuse", [{ shape: POLYGON, parts: [COVER], properties: { kind: "urban", min_zoom: single(16), sort_rank: 32 } }]],
		["pois", TILE_PLACES.here(id, knownBy("here", places))],
		["roads", roads("here").map(({ name: street, kind, parts }) => ({ shape: LINE, parts, properties: { kind: ROADS.here[kind][0], kind_detail: ROADS.here[kind][1], min_zoom: 12, name: street, sort_rank: kind === "main" ? 360 : 354 } }))],
	]));
	tiles(`${name}-tomtom`, tile([
		["land_use", [{ id: 1, shape: POLYGON, parts: [COVER], properties: { category: "urban", display_class: 1, group: "artificial", primary_tag: "lds:residential" } }]],
		["poi", TILE_PLACES.tomtom(id, knownBy("tomtom", places))],
		["roads", roads("tomtom").map(({ name: street, kind, parts }) => ({ shape: LINE, parts, properties: { category: ROADS.tomtom[kind][0], display_class: kind === "main" ? 2 : 1, name: street, subcategory: ROADS.tomtom[kind][1] } }))],
	]));
	tiles(`${name}-esri`, tile(TILE_PLACES.esri(id, knownBy("esri", places), true)));
	tiles(`${name}-mapbox`, tile([["poi_label", TILE_PLACES.mapbox(id, knownBy("mapbox", places))]]));
}

/** What a street of shops is made of. */
const SHOPS = [
	"restaurant", "restaurant", "bistro", "bistro", "pizzeria", "snack", "creperie", "cafe", "cafe", "coffee", "bar", "pub", "bakery", "pastry", "grocery", "greengrocer", "wine", "cheese", "chocolate",
	"clothes", "clothes", "clothes", "shoes", "books", "florist", "optician", "jewelry", "toys", "hairdresser", "hairdresser", "beauty", "laundry", "bank", "estate", "insurance", "gallery", "doctor", "vet", "school",
];

/**
 * The street of the shops, Cours des Trois-Comètes, and the street of the tram that crosses it. The bakery is known to
 * three services under three names; the café is twice in TomTom's; the snack bar is written one way on Mapbox's map
 * and another by HERE and by TomTom, across the street from a theatre whose name leaves its own no room from afar.
 */
function shoppingStreet() {
	const id = tileOf(spot(-140, 754), 16);
	const snack = spot(-230, 733);
	const fixed = [
		{ name: "Au Croissant de Lune", trade: "bakery", plan: [-140, 754], here: true, tomtom: "Au Croissant De Lune", esri: "Au Croissant de Lune cours des Trois-Comètes", mapbox: true },
		{ name: "Pharmacie des Trois-Comètes", trade: "pharmacy", plan: [60, 751], here: true, tomtom: "Pharmacie des Trois Comètes", esri: true, mapbox: true },
		{ name: "Le Nadir", trade: "ices", plan: [-12, 733], here: true, esri: true },
		{ name: "L'Heure Bleue", trade: "cafe", plan: [-96, 733], here: true, tomtom: true, esri: true },
		{ name: "L'Heure Bleue Café", trade: "coffee", plan: [-88, 731], tomtom: true },
		{ name: "Tac'Oz Comète", trade: "snack", plan: [-230, 733], here: "Tac'Oz Comète Vieux-Port", tomtom: "Tac'Oz Comète Sainte-Lune Vieux-Port", mapbox: "Tacos comète", rank: 3, mapboxAt: snack },
		{ name: "Théâtre du Fanal", trade: "theatre", plan: [-230, 752], here: true, esri: true, mapbox: true, mapboxAt: moved(snack, 0, 19.3) },
		{ name: "Maison Cassiopée", trade: "chocolate", plan: [22, 733], here: true, tomtom: true, mapbox: true },
		{ name: "Trois-Comètes", trade: "tram", plan: [-55, 742], here: true, tomtom: true, esri: "Station Trois-Comètes", hereMore: { is_tram: true }, tomtomMore: { modality: "tram" } },
	];
	// Mapbox's map knows nothing of the far end of the street of the tram, nor of the doors next to the theatre.
	const unknown = ([x, y]) => (Math.abs(x + 55) < 20 && y > 870) || Math.abs(x + 230) < 80;
	return [id, placesAlong(7, id, [[[-330, 742], [120, 742]], [[-55, 530], [-55, 960]]], fixed, SHOPS, 90, unknown)];
}

streetTiles("cometes", ...shoppingStreet());

/** What a street where people live is made of. */
const HOMES = ["bakery", "grocery", "pharmacy", "hairdresser", "doctor", "school", "laundry", "cafe", "restaurant", "bank", "estate", "florist", "fitness", "post", "vet", "snack"];

/**
 * A quieter street, Allée des Noctiluques: a residence that Mapbox's map, HERE and TomTom each name their own way, a
 * car rental and a tram stop among Esri's places.
 */
function quietStreet() {
	const id = tileOf(spot(-160, 1177), 16);
	const fixed = [
		{ name: "Résidence Séléné", trade: "hotel", plan: [-160, 1177], here: "Séléné", tomtom: "Sarl Séléné", esri: true, mapbox: "Résidence Séléné Sainte-Lune" },
		{ name: "Orbite Location", trade: "hire", plan: [-20, 1157], here: true, tomtom: true, esri: true, mapbox: true },
		{ name: "Noctiluques", trade: "tram", plan: [-55, 1166], here: true, tomtom: true, esri: "Station Noctiluques", hereMore: { is_tram: true }, tomtomMore: { modality: "tram" } },
		{ name: "Luna Burger", trade: "snack", plan: [48, 1175], here: true, tomtom: true, mapbox: "Lunaburger Sainte-Lune Noctiluques" },
	];
	return [id, placesAlong(11, id, [[[-250, 1166], [120, 1166]], [[-55, 960], [-55, 1166]], [[-55, 960], [120, 960]]], fixed, HOMES, 26, () => false)];
}

streetTiles("noctiluques", ...quietStreet());

// ----- The weather: AccuWeather -----

/** The morning the weather is asked: a Saturday, two days after the rest. */
const WEATHER_DAY = Date.UTC(2026, 11, 19, 6, 0, 0);
const WEATHER_PLACE = "9000001";
const weatherLink = (page, more = "") => `http://www.accuweather.com/fr/fr/vieux-port/${WEATHER_PLACE}/${page}/${WEATHER_PLACE}${more}`;
const fahrenheit = (celsius) => Math.round((celsius * 9) / 5 + 32);

/** The place its forecasts are for: the middle of the cell of the grid the town is in. */
answer("accuweather_place", {
	Version: 1, Key: WEATHER_PLACE, Type: "City", Rank: 85, LocalizedName: QUARTER, EnglishName: QUARTER, PrimaryPostalCode: "",
	Country: { ID: "FR", LocalizedName: COUNTRY, EnglishName: COUNTRY },
	AdministrativeArea: { ID: "00", LocalizedName: COUNTY, EnglishName: COUNTY, Level: 1, LocalizedType: "Département", EnglishType: "Department", CountryID: "FR" },
	TimeZone: { Code: "CET", Name: "Europe/Paris", GmtOffset: 1, IsDaylightSaving: false, NextOffsetChange: "2027-03-28T01:00:00Z" },
	GeoPosition: { Latitude: 46.125, Longitude: -0.425 }, IsAlias: false, ParentCity: { Key: "9000000", LocalizedName: TOWN, EnglishName: TOWN },
});

/** A measure in both systems, as the current conditions give every one. */
const both = (metric, metricUnit, imperial, imperialUnit, more = {}) => ({ Metric: { Value: metric, Unit: metricUnit, UnitType: 0, ...more }, Imperial: { Value: imperial, Unit: imperialUnit, UnitType: 0, ...more } });

answer("accuweather_now", [{
	LocalObservationDateTime: paris(WEATHER_DAY + 81 * 60_000), EpochTime: (WEATHER_DAY + 81 * 60_000) / 1000, WeatherText: "Averses", WeatherIcon: 12, HasPrecipitation: true, PrecipitationType: "Rain", IsDayTime: false,
	Temperature: both(7.4, "C", 45, "F"), RealFeelTemperature: both(-0.4, "C", 31, "F", { Phrase: "Froid" }), RelativeHumidity: 88,
	Wind: { Direction: { Degrees: 248, Localized: "OSO", English: "WSW" }, Speed: both(18.5, "km/h", 11.5, "mi/h") }, WindGust: { Speed: both(33.3, "km/h", 20.7, "mi/h") },
	UVIndex: 0, UVIndexText: "Minimum", Visibility: both(8, "km", 5, "mi"), CloudCover: 95, Pressure: both(1004, "mb", 29.65, "inHg"), Precip1hr: both(1.2, "mm", 0.05, "in"),
	MobileLink: weatherLink("current-weather"), Link: weatherLink("current-weather"),
}]);

/** Hour by hour from nine: rain, then a clearing. The last hour is one AccuWeather has not finished filling in. */
const HOURS = [
	[12, "Averses", 7.6, 80], [12, "Averses", 8.1, 72], [18, "Pluie", 8.9, 65], [18, "Pluie", 9.8, 51], [7, "Nuageux", 10.6, 30], [6, "Plutôt nuageux", 11.2, 20], [4, "Passages nuageux", 10.9, 9],
	[3, "Partiellement ensoleillé", 10.1, 4], [35, "Partiellement nuageux", 9, 2], [34, "Plutôt dégagé", 8.2, 0], [33, "Ciel dégagé", 7.5, 0], [33, "Ciel dégagé", 6.9, 0], [33, "Ciel dégagé", null, 0],
];

function weatherHours(metric) {
	return HOURS.map(([icon, phrase, celsius, chance], i) => {
		const time = WEATHER_DAY + (2 + i) * 3_600_000;
		const hour = { DateTime: paris(time), EpochDateTime: time / 1000, WeatherIcon: icon, IconPhrase: phrase };
		if (celsius !== null) hour.HasPrecipitation = icon === 12 || icon === 18;
		hour.IsDaylight = icon < 33;
		if (celsius !== null) hour.Temperature = metric ? { Value: celsius, Unit: "C", UnitType: 17 } : { Value: fahrenheit(celsius), Unit: "F", UnitType: 18 };
		hour.PrecipitationProbability = chance;
		if (celsius !== null) hour.MobileLink = weatherLink("hourly-weather-forecast");
		return hour;
	});
}

answer("accuweather_hours", weatherHours(true));
answer("accuweather_hours_imperial", weatherHours(false));

/** Five days: lowest and highest, the day's sky and the night's with the chance of rain or snow, when the sun rises and sets. */
const DAYS = [
	[5.9, 11.4, [12, "Averses le matin", 81], [35, "Partiellement nuageux", 12], [520, 1038]],
	[4.2, 9.8, [6, "Plutôt nuageux", 25], [38, "Nuit plutôt nuageuse", 20], [521, 1038]],
	[1, 6.1, [1, "Ensoleillé et froid", 2], [33, "Ciel dégagé", 1], [521, 1039]],
	[-2.6, 3.3, [22, "Neige, 2 à 4 cm", 88, "Neige"], [44, "Quelques flocons", 60], [522, 1039]],
	[0.3, 7, [4, "Passages nuageux", 10], [36, "Passages nuageux la nuit", 7], [522, 1040]],
];

function weatherDays(metric) {
	const degrees = (celsius) => (metric ? { Value: celsius, Unit: "C", UnitType: 17 } : { Value: fahrenheit(celsius), Unit: "F", UnitType: 18 });
	const half = ([icon, phrase, chance, short]) => ({ Icon: icon, IconPhrase: short ?? phrase, HasPrecipitation: chance >= 60, ShortPhrase: phrase, LongPhrase: phrase, PrecipitationProbability: chance });
	return {
		Headline: { EffectiveDate: paris(WEATHER_DAY), EffectiveEpochDate: WEATHER_DAY / 1000, Severity: 5, Text: "Averses jusqu'en début d'après-midi", Category: "rain", MobileLink: weatherLink("daily-weather-forecast") },
		DailyForecasts: DAYS.map(([low, high, day, night, [rise, set]], i) => {
			const date = WEATHER_DAY + i * 86_400_000;
			// The day is given from seven in the morning; the sun's hours are minutes after midnight.
			const sun = (minutes) => date + (minutes - 420) * 60_000;
			return {
				Date: paris(date), EpochDate: date / 1000, Sun: { Rise: paris(sun(rise)), EpochRise: sun(rise) / 1000, Set: paris(sun(set)), EpochSet: sun(set) / 1000 },
				Temperature: { Minimum: degrees(low), Maximum: degrees(high) }, Day: half(day), Night: half(night), MobileLink: weatherLink("daily-weather-forecast", `?day=${1 + i}`),
			};
		}),
	};
}

answer("accuweather_days", weatherDays(true));
answer("accuweather_days_imperial", weatherDays(false));
