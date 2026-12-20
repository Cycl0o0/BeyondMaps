import { createMemo, createSignal, For, type JSX, Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { factsOf, type Verdict, vote } from "../core/agreement.ts";
import { bearing, distance, quick } from "../core/geodesy.ts";
import { lambert93, mercatorMeters, metersPerPixel, plusCode, sun, tileOf, tilePath, utm, written } from "../core/grids.ts";
import { decimal, dms, type LatLon } from "../core/latlon.ts";
import { declination } from "../core/magnetism.ts";
import { type Address, type By, entries, type Found, keysOf, SERVICES, type Service, serviceLabel, whereOf } from "../core/place.ts";
import { isHere, mapWord, type Nearby, type Trait } from "../core/surroundings.ts";
import { folded } from "../core/text.ts";
import { heightOf, type PointInfo } from "../data/ground.ts";
import { keepHere, park } from "../model/here.ts";
import { copy, share } from "../model/links.ts";
import { map } from "../model/map.ts";
import { homely, openAround } from "../model/places.ts";
import { openSearch } from "../model/search.ts";
import { back } from "../model/stack.ts";
import type { HerePanel } from "../panels.ts";
import { saved } from "../state/places.ts";
import { type Fix, fix, heading } from "../state/position.ts";
import { compass, failureText, format, homeCountry, language, say, type Text } from "../words.ts";
import { now } from "./clock.ts";
import { ActionButton, type Cell, Cells, DiscButton, Stripes, Heading, Icon, Notice, Rule, TitleHead, WaitingRows } from "./components.tsx";
import { PointTools } from "./tools.tsx";
import { TopoAsk } from "./ask.tsx";

// ----- a sheet of facts (ui/PointUi.kt) -----

interface FactLine {
	name: string;
	value: string;
	mark?: JSX.Element;
}

/** Facts on a quiet ground, under their title: a label and what it says, side by side. The text can be selected. */
const FactSheet = (p: { title: string; trailing?: JSX.Element; rows: FactLine[] }) => (
	<>
		<Heading text={p.title} class="sheet-head">
			{p.trailing}
		</Heading>
		<dl class="sheet">
			<For each={p.rows}>
				{(row) => (
					<div class="fact">
						<dt class="small soft">{row.name}</dt>
						<dd class="figures">{row.value}</dd>
						{row.mark}
					</div>
				)}
			</For>
		</dl>
	</>
);

const marked = (v: Verdict<unknown> | null | undefined) => (v && keysOf(v.differ).length > 0 ? <Stripes agree={v.agree} differ={keysOf(v.differ)} /> : undefined);

// ----- the address, part by part -----

/** Every part of the address of a point, voted on by the services; a part they do not agree on shows who says so. */
export function AddressFacts(p: { found: Found; point: LatLon }) {
	const facts = createMemo(() => factsOf(p.found.by));
	const part = (get: (a: Address) => string | null | undefined) =>
		vote(Object.fromEntries(entries(p.found.by).flatMap(([s, place]) => (get(place.address) ? [[s, get(place.address)]] : []))) as By<string>, folded);
	const matched = () => (entries(p.found.by).some(([, place]) => place.kind === "Address") ? "Address" : p.found.best.kind);
	const rows = createMemo(() => {
		const parts: [Text, Verdict<string> | null][] = [
			// Without a number, the street says it all.
			["address", matched() === "Address" ? facts().address : null],
			["street", part((a) => a.street)],
			["neighborhood", part((a) => a.neighborhood)],
			["postcode", part((a) => a.postcode)],
			["city", part((a) => a.city)],
			["district", part((a) => a.district)],
			["region", part((a) => a.region)],
			["country", part((a) => (a.country ? (a.countryCode ? `${a.country} (${a.countryCode})` : a.country) : null))],
		];
		const out: FactLine[] = parts.flatMap(([name, v]) => (v ? [{ name: say(name), value: v.value, mark: marked(v) }] : []));
		if (p.found.best.fullAddress) out.push({ name: say("full_address"), value: p.found.best.fullAddress });
		out.push({ name: say("matched"), value: say(matched() === "Address" ? "matched_number" : matched() === "Street" ? "matched_street" : "matched_area") });
		return out;
	});
	// An area holds the point: where its own point lies says nothing.
	const away = () =>
		entries(p.found.by)
			.filter(([, place]) => place.kind === "Address")
			.map(([s, place]): [Service, number] => [s, quick(place.position, p.point)])
			.sort((a, b) => a[1] - b[1]);
	return (
		<>
			<FactSheet title={say("address")} trailing={<Stripes agree={facts().position?.agree ?? []} differ={keysOf(facts().position?.differ ?? {})} />} rows={rows()} />
			<Show when={away().length > 0}>
				<p class="sheet-note small soft">{say("address_placed", away().map(([s, m]) => `${format().distance(m)} (${serviceLabel[s]})`).join(", "))}</p>
			</Show>
		</>
	);
}

// ----- what is around -----

const TRAIT: Record<Trait, Text> = {
	LandUse: "trait_land", LandCover: "trait_land", Building: "trait_building", Road: "trait_road", Water: "trait_water", Waterway: "trait_waterway", Nature: "trait_nature", Stop: "trait_stop", Place: "trait_place", Airport: "trait_airport", Locality: "trait_locality",
};

const ON_FOOT = new Set(["footway", "path", "pedestrian", "steps", "sidewalk", "living street", "walkway"]);

function iconOf(n: Nearby): string {
	const has = (word: string) => n.kind?.includes(word) === true;
	switch (n.trait) {
		case "LandUse": case "LandCover":
			return icons.Ground;
		case "Building":
			return icons.Services;
		case "Road":
			return n.kind && ON_FOOT.has(n.kind) ? icons.Walk : n.kind === "cycleway" ? icons.Bike : has("rail") || n.kind === "tram" ? icons.Rail : icons.Street;
		case "Water": case "Waterway":
			return icons.Water;
		case "Nature":
			return icons.Park;
		case "Stop":
			return has("tram") ? icons.Tram : has("rail") || has("train") ? icons.Rail : icons.Bus;
		case "Place":
			return icons.Pin;
		case "Airport":
			return icons.Airport;
		case "Locality":
			return icons.Area;
	}
}

const FIRST = 7;

/** How high the point is, and what is at and around it, with who says so. */
export function AroundFacts(p: { info: PointInfo | null }) {
	const [all, setAll] = createSignal(false);
	const [heights, setHeights] = createSignal(false);
	const height = createMemo(() => (p.info ? heightOf(p.info) : null));
	// What the ground is used for has as many names as there are services: one line for them all.
	const land = createMemo(() => (p.info?.around ?? []).filter((n) => isHere(n) && (n.trait === "LandUse" || n.trait === "LandCover")));
	const list = createMemo<Nearby[]>(() => {
		const ground = land()[0];
		const rest = (p.info?.around ?? []).filter((n) => !land().includes(n));
		return ground ? [{ ...ground, kind: null, by: SERVICES.filter((s) => land().some((n) => n.by.includes(s))) }, ...rest] : rest;
	});
	const more = (n: Nearby, first: boolean) => {
		const kind = first && land().length > 0 ? [...new Set(land().flatMap((l) => (l.kind ? [mapWord(l.kind, language())] : [])))].join(", ") : n.kind ? mapWord(n.kind, language()) : null;
		return [kind && kind !== n.name?.toLowerCase() ? kind : null, n.heightM ? say("tall", String(format().elevation(n.heightM))) : null].filter(Boolean).join(" · ");
	};
	const waiting = () => p.info === null || (p.info.waiting && p.info.around.length === 0 && height() === null);
	const said = (s: Service): string | null => {
		const f = format();
		const band = p.info?.band;
		if (s === "Mapbox") return band ? `${f.elevation(band[0]).value}–${f.elevation(band[1])}` : null;
		const h = p.info?.heights[s];
		return h === undefined ? null : String(f.elevation(h));
	};
	return (
		<>
			<Heading text={say("surroundings")} class="sheet-head">
				<Show when={p.info?.waiting !== false}>
					<Stripes agree={[]} heard={p.info?.heard ?? []} silent />
				</Show>
			</Heading>
			<Show when={!waiting()} fallback={<WaitingRows count={3} />}>
				<div class="around">
					<Show when={height()}>
						{(h) => (
							<button type="button" class="around-line tap" aria-expanded={heights()} onClick={() => setHeights(!heights())}>
								<AroundRow icon={icons.Mountain} title={say("elevation")} more="" distance={`≈\u00a0${format().elevation(h().value)}`} agree={h().agree} differ={keysOf(h().differ)} />
								<Show when={heights()}>
									<span class="heights">
										<For each={SERVICES.filter((s) => said(s) !== null)}>
											{(s) => (
												<span class="heights-line">
													<span class="small soft">{serviceLabel[s]}</span>
													<span class="figures">{said(s)}</span>
												</span>
											)}
										</For>
									</span>
								</Show>
							</button>
						)}
					</Show>
					<Show when={list().length === 0 && p.info?.waiting === false}>
						<p class="around-none small soft">{keysOf(p.info?.failed ?? {}).length >= 4 ? failureText(entries(p.info!.failed)[0]![1]) : say("nothing_around")}</p>
					</Show>
					<For each={all() ? list() : list().slice(0, FIRST)}>
						{(n, i) => {
							const row = () => <AroundRow icon={iconOf(n)} title={n.name ?? say(TRAIT[n.trait])} more={more(n, i() === 0)} distance={isHere(n) ? say("at_the_point") : String(format().distance(n.distance))} agree={n.by} />;
							return (
								<>
									<Show when={i() > 0 || height()}>
										<Rule from={96} through />
									</Show>
									<Show when={n.at && !isHere(n)} fallback={<div class="around-line">{row()}</div>}>
										<button type="button" class="around-line tap" onClick={() => openAround(n)}>
											{row()}
										</button>
									</Show>
								</>
							);
						}}
					</For>
					<Show when={list().length > FIRST}>
						<button type="button" class="more-row label tap" aria-expanded={all()} onClick={() => setAll(!all())}>
							{all() ? say("less") : say("see_all", list().length)}
						</button>
					</Show>
				</div>
			</Show>
		</>
	);
}

const AroundRow = (p: { icon: string; title: string; more: string; distance: string; agree: readonly Service[]; differ?: readonly Service[] }) => (
	<span class="around-row">
		<span class="around-distance figures soft">{p.distance}</span>
		<Icon of={p.icon} size={18} class="around-icon" />
		<span class="around-words figures">
			{p.title}
			<Show when={p.more}>
				<span class="around-more soft">{`  ${p.more}`}</span>
			</Show>
		</span>
		<Stripes agree={p.agree} differ={p.differ ?? []} />
	</span>
);

// ----- numbers of the point -----

/** The point on every grid, and what depends on where it is. */
export function CoordinateFacts(p: { point: LatLon; mine?: boolean }) {
	const rows = createMemo((): FactLine[] => {
		const { point } = p;
		const f = format();
		const here = p.mine ? null : fix()?.position;
		const zoom = Math.min(22, Math.max(0, Math.trunc(map.restingZoom)));
		const [east, north] = mercatorMeters(point);
		const [l93, grid] = [lambert93(point), utm(point)];
		const magnetic = declination(point, Date.now());
		const day = sun(new Date(), point);
		const towards = here ? bearing(here, point) : 0;
		return [
			{ name: say("latitude"), value: point.lat.toFixed(6) },
			{ name: say("longitude"), value: point.lon.toFixed(6) },
			{ name: "DMS", value: dms(point) },
			...(here ? [{ name: say("from_you"), value: `${f.distance(distance(here, point))} · ${Math.round(towards)}° ${compass(towards)}` }] : []),
			{ name: "Plus Code", value: plusCode(point) },
			...(l93 ? [{ name: "Lambert-93", value: written(l93) }] : []),
			...(grid ? [{ name: `UTM ${grid.zone}`, value: written(grid) }] : []),
			{ name: "EPSG:3857", value: written({ zone: "", east, north }) },
			{ name: say("tile"), value: tilePath(tileOf(point, zoom)) },
			{ name: say("ground_resolution"), value: say("per_pixel", f.decimal(metersPerPixel(point.lat, zoom), zoom > 12 ? 2 : 0), zoom) },
			{ name: say("declination"), value: `${f.decimal(Math.abs(magnetic), 1)}° ${compass(magnetic >= 0 ? 90 : 270)}` },
			{ name: say("sun"), value: day.rise !== null && day.set !== null ? `${f.time(day.rise)} – ${f.time(day.set)}` : say(day.alwaysUp ? "sun_up" : "sun_down") },
		];
	});
	return <FactSheet title={say("coordinates")} trailing={<DiscButton icon={icons.Copy} label={say("copy")} look="plain" onClick={() => void copy(decimal(p.point))} />} rows={rows()} />;
}

// ----- where the person is -----

const addressLine = (p: HerePanel): string | null => {
	const best = p.found?.best;
	const where = best && whereOf(best);
	return where ? homely(where, best.address, homeCountry()) : null;
};

export const HereHead = (p: { of: HerePanel }) => (
	<TitleHead title={say("my_position")} under={addressLine(p.of)} onClose={back}>
		<Show when={fix()}>{(f) => <DiscButton icon={icons.Share} label={say("share")} onClick={() => void share(p.of.found?.best.name ?? say("my_position"), f().position)} />}</Show>
	</TitleHead>
);

export function HereBody(p: { of: HerePanel }) {
	const parked = () => saved().some((s) => s.role === "Parked" && fix() && quick(fix()!.position, s.position) < 30);
	const cells = (f: Fix): Cell[] => {
		const u = format();
		const turned = f.course ?? heading();
		return [
			...(f.accuracyM === null ? [] : [{ name: say("accuracy"), value: () => `±\u00a0${u.distance(f.accuracyM!)}` }]),
			...(f.altitudeM === null ? [] : [{ name: say("elevation"), value: () => String(u.elevation(f.altitudeM!)) }]),
			...(f.speed === null ? [] : [{ name: say("speed"), value: () => String(u.speed(f.speed!)) }]),
			...(turned === null ? [] : [{ name: say("heading"), value: () => `${Math.round(turned) % 360}° ${compass(turned)}` }]),
		];
	};
	return (
		<Show when={fix()} fallback={<Notice class="here-waiting" text={say("waiting_position")} icon={icons.Target} />}>
			{(f) => (
				<>
					<div class="actions">
						<ActionButton icon={icons.Search} label={say("nearby")} primary onClick={() => openSearch()} />
						<ActionButton icon={icons.Parking} label={say(parked() ? "forget" : "park_here")} onClick={() => park(f().position, p.of.found ? whereOf(p.of.found.best) : null)} />
						<ActionButton icon={icons.Plus} label={say("save")} onClick={() => keepHere(f().position, p.of.found)} />
					</div>
					<Cells of={cells(f())} />
					<PointTools at={f().position} name={null} />
					<TopoAsk questions={[say("ask_try_here"), say("ask_q_bike_near")]} />
					<Show when={p.of.found} fallback={<Show when={p.of.failure}>{(why) => <Notice class="here-failed" text={failureText(why())} icon={icons.Offline} />}</Show>}>
						{(found) => <AddressFacts found={found()} point={p.of.at ?? f().position} />}
					</Show>
					<Show when={p.of.looking}>
						<AroundFacts info={p.of.info} />
					</Show>
					<CoordinateFacts point={f().position} mine />
					<FactSheet title={say("signal")} rows={signal(f())} />
				</>
			)}
		</Show>
	);
}

function signal(f: Fix): FactLine[] {
	const seconds = Math.max(0, Math.round((now() - f.at) / 1000));
	return [
		{ name: say("source"), value: say("this_browser") },
		{ name: say("age"), value: seconds < 15 ? say("just_now") : say("seconds_ago", seconds) },
		...(f.altitudeAccuracyM === null ? [] : [{ name: say("accuracy_height"), value: `±\u00a0${format().elevation(f.altitudeAccuracyM)}` }]),
	];
}
