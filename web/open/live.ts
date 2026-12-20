// The page a link to a live position opens: the map, and over it the card that says who, where, and how long ago. The
// link carries the key; the server passes on what it cannot read. Nothing here comes from anywhere else but the map.
import * as icons from "../shared/generated/icons.ts";
import { type Bytes, deriveShare, parseFragment, ShareConnection, type ShareUpdate } from "../shared/protocol.ts";
import { Card } from "./card.ts";
import { type MakeGround, PositionMap, type Spot } from "./map.ts";
import { ageOf, isOver, type Phase, phaseOf, phoneTime, whoOf } from "./phase.ts";
import { decimal, Figures, imperialIn, languageOf, placeOf, wordsIn } from "./words.ts";

const language = languageOf(navigator.languages);
const words = wordsIn(language);
const figures = new Figures(language, imperialIn(navigator.languages));
const region = new Intl.Locale(navigator.languages[0] ?? language).region;
/** A share that ends on arrival is given a day at most by the phone: its end is not worth telling. */
const DAY_MS = 24 * 60 * 60 * 1000;
/** The server does not say whether there is a map for longer than this. */
const ASK_MS = 8_000;
/** A battery that charges: Phosphor's `lightning`, filled (the app's own is that of a station for cars). */
const BOLT = "M213.85,125.46l-112,120a8,8,0,0,1-13.69-7l14.66-73.33L45.19,143.49a8,8,0,0,1-3-13l112-120a8,8,0,0,1,13.69,7L153.18,90.9l57.63,21.61a8,8,0,0,1,3,12.95Z";

function element<T extends Element = HTMLElement>(id: string): T {
	const found = document.getElementById(id);
	if (!found) throw new Error(`the page has no #${id}`);
	return found as unknown as T;
}

/** Writes a text, and only when it changes: a screen reader is on it, or a selection. */
function say(target: Element, text: string): void {
	if (target.textContent !== text || target.childElementCount > 0) target.textContent = text;
}

function draw(target: Element, path: string): void {
	target.querySelector("path")!.setAttribute("d", path);
}

const root = document.documentElement;
const body = document.body;
const dark = matchMedia("(prefers-color-scheme: dark)");

function dress(): void {
	root.dataset.theme = dark.matches ? "dark" : "light";
}

root.lang = language;
dress();
element("unstarted").remove();

const ui = {
	disc: element("disc"),
	who: element("who"),
	name: element("name"),
	status: element("status"),
	say: element("say"),
	whose: element<HTMLImageElement>("whose"),
	title: element("title"),
	under: element("under"),
	trip: element("trip"),
	notice: element("notice"),
	noticeText: element("notice-text"),
	retry: element<HTMLButtonElement>("retry"),
	again: element<HTMLButtonElement>("again"),
	actions: element("actions"),
	directions: element<HTMLAnchorElement>("directions"),
	copy: element<HTMLButtonElement>("copy"),
	cells: element("cells"),
	share: element("share"),
	controls: element("controls"),
	locate: element<HTMLButtonElement>("locate"),
	compass: element<HTMLButtonElement>("compass"),
	follow: element<HTMLButtonElement>("follow"),
	credits: element("credits"),
	announcer: element("announcer"),
};
/** On the owner's own page the server has written who it is, and put their picture (src/pages.ts). */
const who = body.dataset.who;
const face = ui.disc.querySelector("img");
/** While they are waited for, it takes the place of the icon beside what the card says. */
const expected = face && (face.cloneNode() as HTMLImageElement);
if (expected) {
	expected.className = "say";
	expected.hidden = true;
	ui.say.after(expected);
}

draw(ui.disc, icons.Live);
draw(ui.directions, icons.Directions);
draw(ui.copy, icons.Copy);
draw(ui.locate, icons.Locate);
draw(ui.follow, icons.Locate);
draw(ui.again, icons.Refresh);
draw(element("closer"), icons.Plus);
draw(element("farther"), icons.Minus);
say(ui.directions.querySelector(".label")!, words.directions);
say(ui.copy.querySelector(".label")!, words.coordinates);
ui.copy.setAttribute("aria-label", words.copyCoordinates);
say(element("left-label"), words.timeLeft);
say(ui.retry, words.retry);
say(ui.again.querySelector("span")!, words.retry);
element("handle").setAttribute("aria-label", words.handle);
for (const [id, label] of [["locate", words.follow()], ["closer", words.closer], ["farther", words.farther], ["compass", words.north]] as const) element(id).setAttribute("aria-label", label);

function announce(text: string): void {
	ui.announcer.textContent = text;
}

// ----- the card and the map -----

let cover = 0;
let map: PositionMap | null = null;
const wide = matchMedia("(min-width: 600px)");

/** What the card leaves of the map. */
function insets() {
	return wide.matches ? { top: 0, right: 0, bottom: 0, left: 402 } : { top: 8, right: 0, bottom: Math.min(cover, innerHeight * 0.62) + 8, left: 0 };
}

new Card({ card: element("card"), handle: element<HTMLButtonElement>("handle"), head: element("head"), body: element("body"), content: element("content"), foot: element("foot") }, (height) => {
	cover = height;
	root.style.setProperty("--under", `${Math.round(height + 8)}px`);
	map?.setInsets(insets());
});

/**
 * The map of the app, Mapbox's. Its token is the owner's: the server gives it to whoever holds the link to a share that
 * runs, and to no one else.
 */
async function mapboxFor(secret: Bytes): Promise<MakeGround> {
	const { id } = await deriveShare(secret);
	const answer = await fetch(`/api/v1/shares/${id}/map`, { signal: AbortSignal.timeout(ASK_MS) });
	if (!answer.ok) throw new Error(`no map here: ${answer.status}`);
	const { token } = (await answer.json()) as { token: string };
	return (await import("./mapbox.ts")).mapbox(token);
}

/** OpenStreetMap's, when that one cannot be had: someone is looked for. */
const osm = async (): Promise<MakeGround> => (await import("./osm.ts")).osm;

/** The makers of a map, in the order they are asked. The first is asked for while the link is being opened. */
let makers: (() => Promise<MakeGround>)[] = [];

async function showMap(first: Spot | null): Promise<void> {
	for (let make = makers.shift(); make; make = makers.shift()) {
		try {
			const ground = await make();
			if (map) {
				map.change(ground);
			} else {
				// Meanwhile a position may have come.
				const start = latest ? spotOf(latest) : first;
				map = new PositionMap(element("map"), ground, {
					night: dark.matches, language, label: words.map, insets: insets(), face: face?.src ?? null,
					onFollowing: (following) => {
						ui.follow.hidden = following || !latest;
						ui.locate.toggleAttribute("data-off", !following);
					},
					onBearing: (degrees) => {
						const turned = Math.abs(((degrees + 540) % 360) - 180) > 1;
						ui.compass.hidden = !turned;
						ui.compass.querySelector("svg")!.style.rotate = `${-degrees}deg`;
					},
					onFailed: () => {
						makers = makers.filter((m) => m === osm);
						void showMap(null);
					},
				}, start);
				if (start) {
					ui.controls.hidden = false;
					map.show(start);
					map.setState(phase === "live" ? "live" : isOver(phase) ? "over" : "old");
				}
			}
			// Mapbox writes its own on its map.
			ui.credits.hidden = make !== osm;
			return;
		} catch {
			// The next one, if there is one.
		}
	}
	noMap = true;
	tell();
}

/** This browser cannot draw a map: the card still says where. */
let noMap = false;
let asked = false;

dark.addEventListener("change", () => {
	dress();
	map?.setNight(dark.matches);
});
ui.locate.addEventListener("click", () => map?.follow());
ui.follow.addEventListener("click", () => {
	map?.follow();
	ui.locate.focus();
});
ui.compass.addEventListener("click", () => map?.north());
element("closer").addEventListener("click", () => map?.zoomBy(1));
element("farther").addEventListener("click", () => map?.zoomBy(-1));

// ----- what is known -----

let share: ShareConnection | null = null;
let latest: ShareUpdate | null = null;
let phase: Phase = "connecting";
let endedAt: number | null = null;
/** When the last two positions came: the dot glides for as long. */
let cameAt = 0;

const now = () => share?.serverNow() ?? Date.now();

function spotOf(update: ShareUpdate): Spot {
	const p = update.payload;
	const moving = p.still === undefined && (p.spd ?? 0) >= 0.5;
	return { lat: p.lat, lon: p.lon, acc: p.acc, course: moving ? p.crs : undefined, speed: moving ? p.spd : undefined, mode: p.mode, at: p.t };
}

/** A figure under its name, as the app sets a few side by side. What is [beside] it is small, or a [sign] that stands for it. */
function cell(name: string, value: string, beside = "", low = false, sign = ""): HTMLElement {
	const box = document.createElement("div");
	const dt = document.createElement("dt");
	const dd = document.createElement("dd");
	dt.className = "small";
	dd.className = "strong";
	dt.textContent = name;
	dd.textContent = value;
	dd.toggleAttribute("data-low", low);
	if (beside) {
		const small = document.createElement(sign ? "span" : "small");
		small.textContent = ` ${beside}`;
		dd.append(small);
		if (sign) {
			small.className = "sr-only";
			const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
			svg.setAttribute("viewBox", "0 0 256 256");
			svg.setAttribute("aria-hidden", "true");
			svg.append(document.createElementNS("http://www.w3.org/2000/svg", "path"));
			dd.append(svg);
			draw(svg, sign);
		}
	}
	box.append(dt, dd);
	return box;
}

/** What one position says. What only time changes is in `tell`. */
function show(update: ShareUpdate): void {
	const p = update.payload;
	const place = placeOf(p.addr, p.country, region, language);
	say(ui.name, whoOf(p, who) ?? words.position);
	say(ui.title, place?.street ?? decimal(p.lat, p.lon));
	say(ui.under, place ? place.town : words.noAddress);
	ui.under.hidden = place?.town === "";

	const point = `${p.lat.toFixed(6)},${p.lon.toFixed(6)}`;
	ui.directions.href = /iPhone|iPad|Macintosh/.test(navigator.userAgent) ? `https://maps.apple.com/?daddr=${point}` : `https://www.google.com/maps/dir/?api=1&destination=${encodeURIComponent(point)}`;
	ui.copy.disabled = false;
	say(ui.follow.querySelector("span")!, words.follow(whoOf(p, who)));
	ui.locate.setAttribute("aria-label", words.follow(whoOf(p, who)));

	const came = performance.now();
	if (map) {
		ui.controls.hidden = false;
		map.show(spotOf(update), cameAt ? came - cameAt : 0);
	}
	cameAt = came;
	if (!asked) {
		asked = true;
		void showMap(spotOf(update));
	}
}

function tellTrip(update: ShareUpdate): void {
	const p = update.payload;
	ui.trip.hidden = phase === "arrived" || (p.dest === undefined && p.eta === undefined);
	if (ui.trip.hidden) return;
	element("mode").setAttribute("d", { drive: icons.Car, transit: icons.Tram, walk: icons.Walk, cycle: icons.Bike, none: icons.Pin }[p.mode ?? "none"]);
	const how = p.mode ? words.modes[p.mode] : "";
	say(element("to"), [how, p.dest ? words.towards(p.dest) : ""].filter(Boolean).join(" ").replace(/^./, (c) => c.toUpperCase()));
	const figuresRow = element("figures");
	figuresRow.hidden = p.eta === undefined;
	if (p.eta !== undefined) {
		const eta = phoneTime(p.eta, update);
		say(element("arrival"), figures.moment(eta, now()));
		// Once they are silent or no longer share, it is what they expected, and no one knows what is left.
		const known = phase === "live" || phase === "lost";
		say(element("arrival-label"), known ? words.arrival : words.expected);
		element("left-figure").hidden = !known || eta <= now();
		const [value, unit] = figures.timeLeft(eta - now());
		say(element("left"), value);
		say(element("left-unit"), unit);
		say(element("left-said"), figures.duration(eta - now()));
	}
}

function tellCells(update: ShareUpdate): void {
	const p = update.payload;
	const cells: HTMLElement[] = [];
	if (p.still !== undefined) {
		const since = phoneTime(p.still, update);
		cells.push(cell(words.still, figures.moment(since, now()), isOver(phase) || phase === "quiet" ? "" : figures.duration(now() - since)));
	} else if (phase === "live" || phase === "lost") {
		if (p.spd !== undefined) cells.push(cell(words.speed, figures.speed(p.spd).join("\u00A0")));
		if (p.crs !== undefined && (p.spd ?? 0) >= 0.5) cells.push(cell(words.heading, figures.heading(p.crs)));
	}
	if (p.acc !== undefined) cells.push(cell(words.accuracy, figures.accuracy(p.acc)));
	if (p.bat !== undefined) cells.push(cell(words.battery, figures.percent(p.bat), p.chg ? words.charging : "", p.bat <= 15 && !p.chg, BOLT));
	// The same words are left alone: a selection or a screen reader may be on them.
	const text = (list: Iterable<Element>) => [...list].map((c) => c.textContent).join("|");
	if (text(cells) !== text(ui.cells.children)) ui.cells.replaceChildren(...cells);
}

/** How much of the share is left, to the scale of its time. */
function tellShare(): void {
	const s = share!;
	ui.share.hidden = isOver(phase) || !s.endKnown;
	if (ui.share.hidden) return;
	const bar = element("share-bar");
	const text = element("share-text");
	const span = s.expiresAt !== null && s.createdAt !== null ? s.expiresAt - s.createdAt : null;
	const untilThere = latest?.payload.dest !== undefined && span !== null && Math.abs(span - DAY_MS) < 60_000;
	bar.hidden = s.expiresAt === null || span === null || untilThere;
	if (s.expiresAt === null) {
		say(text, words.untilStopped);
	} else if (untilThere) {
		say(text, words.untilThere);
	} else {
		const left = Math.max(0, s.expiresAt - now());
		if (span !== null) element("share-left").style.width = `${(100 * Math.max(0.01, Math.min(1, left / span))).toFixed(2)}%`;
		say(text, words.left(figures.duration(left), figures.moment(s.expiresAt, now())));
	}
}

function notice(icon: string, text: string, retry = false): void {
	ui.notice.hidden = false;
	draw(ui.notice, icon);
	say(ui.noticeText, text);
	ui.retry.hidden = !retry;
}

/** There is no position to show: what there is instead, and what to do about it. */
function nothing(icon: string, [title, about]: readonly string[], retry = false): void {
	const waiting = phase === "waiting";
	ui.who.hidden = true;
	if (expected) expected.hidden = !waiting;
	ui.say.toggleAttribute("hidden", waiting && expected !== null);
	draw(ui.say, icon);
	ui.whose.hidden = waiting;
	say(ui.title, title!);
	say(ui.under, about!);
	ui.actions.hidden = true;
	ui.notice.hidden = true;
	ui.trip.hidden = true;
	ui.cells.replaceChildren();
	ui.again.hidden = !retry;
	// Only a share that runs has a map.
	if (waiting && !asked) {
		asked = true;
		void showMap(null);
	}
}

/** Says what time changes, and what has become of the share. Called every second. */
function tell(): void {
	const before = phase;
	const age = latest ? ageOf(latest, now()) : 0;
	if (share) {
		phase = phaseOf({ state: share.state, endReason: share.endReason, expiresAt: share.expiresAt, endedAt, last: latest, age });
	}
	const changed = phase !== before;
	if (changed) {
		body.dataset.phase = phase;
		map?.setState(phase === "live" ? "live" : isOver(phase) ? "over" : "old");
		if (phase === "live") map?.mend();
	}
	switch (phase) {
		case "connecting":
			return;
		case "waiting":
			nothing(icons.Locate, words.waiting);
			break;
		case "offline":
			nothing(icons.Offline, words.offline, true);
			break;
		case "gone":
			nothing(icons.Link, words.gone);
			break;
		case "cut":
			nothing(icons.Link, words.cut);
			break;
		case "bare":
			nothing(icons.Live, words.bare);
			break;
		case "old":
			nothing(icons.WarningFill, words.old);
			break;
		case "sealed":
			nothing(icons.Key, words.sealed);
			break;
		default:
			tellPosition(latest!, age);
	}
	if (share) tellShare();
	name();
	if (changed) sayPhase(before);
}

function tellPosition(update: ShareUpdate, age: number): void {
	const p = update.payload;
	ui.who.hidden = false;
	ui.say.toggleAttribute("hidden", true);
	if (expected) expected.hidden = true;
	ui.whose.hidden = true;
	ui.actions.hidden = false;
	ui.again.hidden = true;
	const ended = figures.moment(endedAt ?? now(), now());
	const status = {
		live: () => words.live(figures.age(age)),
		quiet: () => words.quiet(figures.duration(age)),
		lost: () => words.lost(figures.age(age)),
		stopped: () => words.stopped(ended),
		expired: () => words.expired(ended),
		arrived: () => words.arrived(ended),
	}[phase as "live"]();
	say(ui.status, status);
	ui.notice.hidden = true;
	if (phase === "quiet") notice(icons.Moon, p.bat !== undefined && p.bat <= 15 && !p.chg ? words.quietLow(figures.percent(p.bat)) : words.quietAbout);
	else if (phase === "lost") notice(icons.Offline, words.lostAbout, true);
	else if (phase === "arrived") notice(icons.Trophy, words.arrivedAbout(p.dest!));
	else if (isOver(phase)) notice(icons.Past, words.overAbout);
	else if (noMap) notice(icons.Layers, words.noMap, true);
	tellTrip(update);
	tellCells(update);
}

/** The title of the tab: the person, and the state. */
function name(): void {
	const { live, quiet, lost, over, arrived } = words.tab;
	const title = latest ? `${whoOf(latest.payload, who) ?? words.position} · ${{ live, quiet, lost, stopped: over, expired: over, arrived }[phase as "live"]}` : `${ui.title.textContent} · BeyondMaps`;
	if (document.title !== title) document.title = title;
}

/** Said aloud when the state changes, and not at each position. */
function sayPhase(before: Phase): void {
	if (phase === "live") {
		if (before === "lost" || before === "quiet") announce(words.said.back);
		else announce(words.said.live([latest!.payload.name, ui.title.textContent, latest!.payload.addr === undefined || ui.under.hidden ? "" : ui.under.textContent].filter(Boolean).join(", ")));
	} else if (phase === "quiet" || phase === "lost") {
		announce(words.said[phase]);
	} else if (latest) {
		announce([ui.status.textContent, ui.noticeText.textContent].filter(Boolean).join(". "));
	} else {
		announce(`${ui.title.textContent}. ${ui.under.textContent}`);
	}
}

// ----- what is done -----

let copied = 0;
ui.copy.addEventListener("click", () => {
	if (!latest) return;
	const label = ui.copy.querySelector(".label")!;
	const text = decimal(latest.payload.lat, latest.payload.lon);
	void navigator.clipboard.writeText(text).then(
		() => {
			say(label, words.copied);
			draw(ui.copy, icons.Check);
			announce(words.said.copied);
			clearTimeout(copied);
			copied = window.setTimeout(() => {
				say(label, words.coordinates);
				draw(ui.copy, icons.Copy);
			}, 2_000);
		},
		// Not allowed to: they are shown, to be copied by hand.
		() => {
			say(ui.title, text);
		},
	);
});
for (const button of [ui.retry, ui.again]) {
	button.addEventListener("click", () => {
		// A part of the page that did not come is only asked for again with the page.
		if (noMap) location.reload();
		else share?.refresh();
	});
}

function begin(): void {
	const secret = parseFragment(location.hash);
	if (!secret) {
		phase = location.hash.length > 1 ? "cut" : "bare";
	} else if (typeof crypto === "undefined" || !crypto.subtle) {
		phase = "old";
	}
	if (!secret || phase === "old") {
		body.dataset.phase = phase;
		tell();
		sayPhase("connecting");
		return;
	}
	const early = mapboxFor(secret);
	early.catch(() => {});
	// The server, or the network, may be there by the time the position is.
	makers = [() => early, () => mapboxFor(secret), osm];
	share = new ShareConnection({ server: location.origin, secret });
	share.on("update", (update) => {
		latest = update;
		show(update);
		tell();
	});
	share.on("state", () => {
		if (share!.state === "ended" || share!.state === "not_found") endedAt = now();
		tell();
	});
	share.start();
	setInterval(tell, 1_000);
	document.addEventListener("visibilitychange", () => {
		if (!document.hidden) {
			share!.refresh();
			tell();
		}
	});
	addEventListener("online", () => {
		share!.refresh();
		map?.mend();
	});
}

begin();
// A link pasted over the one in the address bar is another share.
addEventListener("hashchange", () => location.reload());
