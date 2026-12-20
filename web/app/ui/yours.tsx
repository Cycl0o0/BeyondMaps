import { createSignal, For, type JSX, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { type PaletteId, palettes } from "../../shared/generated/palettes.ts";
import type { Palette } from "../../shared/palette.ts";
import { site } from "../../shared/site.ts";
import type { Avoid } from "../data/directions.ts";
import { hasOtherPlaces, hasWeather, mapAccess } from "../graph.ts";
import { lack } from "../map/bases.ts";
import type { MapView } from "../../shared/standard.ts";
import { setAvoid } from "../model/directions.ts";
import { openPairing } from "../model/pairing.ts";
import { ageOf, isLive, openPhone, phone } from "../model/phone.ts";
import { openSaved } from "../model/places.ts";
import { back, tell } from "../model/stack.ts";
import { exportFile, importFile, loadDevices, loadUsage, openDevices, openSavedList, openUsage, signOut, unlink } from "../model/yours.ts";
import type { Browser, Device, DevicesPanel, IncidentPanel, Used, UsagePanel } from "../panels.ts";
import { pairing, pairs } from "../state/pairing.ts";
import { removePlace, ROLES, saved, savePlace, type SavedPlace } from "../state/places.ts";
import { distanceTo } from "../state/position.ts";
import { clearRecents } from "../state/recents.ts";
import { AVOIDS, BASES, type BaseMap, changeSettings, PALETTES, settings } from "../state/settings.ts";
import { syncVault, unsaved, vaultState } from "../state/vault.ts";
import { failureText, format, locale, say, small, type Text } from "../words.ts";
import { age, duration } from "./clock.ts";
import { arrows, away, DiscButton, Forward, Heading, Icon, IconDisc, ListRow, Notice, Pick, RoleDisc, Rule, StripesDisc, TitleHead, Toggle, Under, WaitingRows, WordButton } from "./components.tsx";
import { Dialog, DialogButton, Menu } from "./menu.tsx";

/** The person's own things, and how the map looks (ui/SettingsUi.kt). */

// ----- what the map shows -----

const LOOKS: [MapView, string, Text][] = [
	["Explore", icons.Compass2, "view_explore"],
	["Drive", icons.Car, "view_traffic"],
	["Transit", icons.Tram, "view_transit"],
	["Satellite", icons.Satellite, "view_satellite"],
];
const STYLES: Record<BaseMap, string> = { Mapbox: "Standard · 3D", Here: "Berlin", TomTom: "Street", Esri: "ArcGIS Navigation" };
const NAMES: Record<BaseMap, string> = { Mapbox: "Mapbox", Here: "HERE", TomTom: "TomTom", Esri: "Esri" };

export const MapHead = () => <TitleHead title={say("map")} onClose={back} />;

export function MapBody() {
	let views!: HTMLDivElement;
	let bases!: HTMLDivElement;
	const lacks = (base: BaseMap) => lack(base, mapAccess()?.services ?? null);
	return (
		<>
			<div class="views" role="radiogroup" aria-label={say("map")} ref={views} onKeyDown={(e) => arrows(e, views)}>
				<For each={LOOKS}>
					{([view, icon, text]) => (
						<button type="button" role="radio" class="view tap" aria-checked={settings().view === view} tabIndex={settings().view === view ? 0 : -1} onClick={() => changeSettings({ view })}>
							<Icon of={icon} size={28} />
							<span class="label clip">{say(text)}</span>
						</button>
					)}
				</For>
			</div>
			{/* A site that draws one map has nothing to choose from. */}
			<Show when={BASES.length > 1}>
				<Heading text={say("base_map")} class="yours-head" />
				<div class="bases" role="radiogroup" aria-label={say("base_map")} ref={bases} onKeyDown={(e) => arrows(e, bases)}>
					<For each={BASES}>
						{(base, i) => (
							<>
								<Show when={i() > 0}>
									<Rule from={56} through />
								</Show>
								<button type="button" role="radio" class="base tap" aria-checked={settings().base === base} tabIndex={settings().base === base ? 0 : -1} disabled={lacks(base) !== null} onClick={() => changeSettings({ base })}>
									<span class="base-stripe" data-service={base} />
									<span class="list-words">
										<span class="row">{NAMES[base]}</span>
										<span class="small soft">{lacks(base) === null ? STYLES[base] : say(lacks(base) === "Key" ? "failure_no_key" : "base_no_style")}</span>
									</span>
									<Show when={settings().base === base}>
										<Icon of={icons.Check} size={20} class="base-check" />
									</Show>
								</button>
							</>
						)}
					</For>
				</div>
			</Show>
			<div class="map-buildings">
				<Toggle title={say("buildings")} about={say("buildings_about")} on={settings().buildings} onChange={(buildings) => changeSettings({ buildings })} />
				<Show when={hasOtherPlaces()}>
					<Toggle title={say("places_other")} about={say("places_other_about")} on={settings().places} onChange={(places) => changeSettings({ places })} />
				</Show>
				<Show when={hasWeather()}>
					<Toggle title={say("weather")} about={say("weather_shown_about")} on={settings().weather} onChange={(weather) => changeSettings({ weather })} />
				</Show>
			</div>
		</>
	);
}

// ----- settings -----

const AVOID: Record<Avoid, Text> = { Tolls: "avoid_tolls_setting", Motorways: "avoid_motorways_setting", Ferries: "avoid_ferries_setting" };

/** Where the site leads out of itself, each when it says where: its code, how to help pay for it, who runs it. */
const LINKS: [string, Text][] = [
	[site.source, "source_code"],
	[site.funding, "support_site"],
	[site.notice, "legal_notice"],
];

const Out = (p: { to: string; text: Text }) => (
	<a class="word-button tap" href={p.to} {...away(p.to)}>
		<Icon of={icons.Open} size={19} />
		<span class="word-text">{say(p.text)}</span>
	</a>
);

export const SettingsHead = () => <TitleHead title={say("yours")} onClose={back} />;

export function SettingsBody() {
	const lead = (title: Text, under: JSX.Element, disc: JSX.Element, go: () => void) => <ListRow title={say(title)} under={under} lead={disc} trailing={<Forward />} onClick={go} />;
	const s = settings;
	/** The phone this browser is paired with, or what pairing one gives. */
	const phoneLine = () => {
		const now = pairing();
		if (now.is !== "linked") return say("pair_row");
		return now.phone ? say("linked_to", now.phone) : say("pair_since", new Intl.DateTimeFormat(locale(), { dateStyle: "medium" }).format(now.since));
	};
	return (
		<>
			{lead("saved_places", <Under>{saved().length}</Under>, <RoleDisc role="Favorite" kind="Place" />, openSavedList)}
			{/* A public site knows nobody: no phone shows itself there. One can be paired with this browser, by a code. */}
			<Show when={!site.public}>
				<PhoneRow />
				{lead("devices", <Under>{say("devices_about")}</Under>, <IconDisc icon={icons.Link} look="work" />, openDevices)}
			</Show>
			<Show when={pairs}>{lead("your_phone", <Under>{phoneLine()}</Under>, <IconDisc icon={icons.Device2} look="work" />, openPairing)}</Show>
			{lead("services", <Under>{say("services_about")}</Under>, <StripesDisc />, openUsage)}
			<VaultNotice />
			<Heading text={say("directions")} class="yours-head" />
			<For each={AVOIDS}>{(a) => <Toggle title={say(AVOID[a])} on={s().avoid.includes(a)} onChange={(on) => setAvoid(null, on ? [...s().avoid, a] : s().avoid.filter((b) => b !== a))} />}</For>
			<Heading text={say("display")} class="yours-head" />
			<Pick
				title={say("theme")}
				options={[
					["System", say("system")],
					["Light", say("theme_light")],
					["Dark", say("theme_dark")],
				]}
				chosen={s().theme}
				onPick={(theme) => changeSettings({ theme })}
			/>
			<Colors />
			<Pick
				title={say("units")}
				options={[
					["Metric", "km"],
					["Imperial", "mi"],
				]}
				chosen={s().units}
				onPick={(units) => changeSettings({ units })}
			/>
			<Pick
				title={say("language")}
				about={say("language_about")}
				options={[
					["", say("browser")],
					["fr", "Français"],
					["en", "English"],
				]}
				chosen={s().language}
				onPick={(language) => changeSettings({ language })}
			/>
			<Toggle title={say("technical")} about={say("technical_about")} on={s().technical} onChange={(technical) => changeSettings({ technical })} />
			<Heading text={say("privacy")} class="yours-head" />
			<p class="yours-text small soft">{site.public ? `${say(pairs ? "privacy_open_phone" : "privacy_open_alone")} ${say("privacy_open")}` : say("privacy_web")}</p>
			<div class="yours-buttons">
				<WordButton
					text={say("clear_recents")}
					onClick={() => {
						clearRecents();
						tell(say("recents_cleared"));
					}}
				/>
				<Show when={!site.public}>
					<WordButton text={say("sign_out")} icon={icons.Lock} onClick={() => void signOut()} />
				</Show>
			</div>
			<div class="yours-about small soft">
				<p>{`BeyondMaps\n${say("license")}`}</p>
				<For each={LINKS}>
					{([address, text]) => (
						<Show when={address}>
							<Out to={address} text={text} />
						</Show>
					)}
				</For>
				<p>{say("credits")}</p>
			</div>
		</>
	);
}

/** The themes to choose from: the plain ones, then the flags. */
function Colors() {
	let group!: HTMLDivElement;
	const plain = (id: PaletteId) => palettes[id].flag.length === 0;
	const swatches = (ids: PaletteId[]) => (
		<div class="swatches">
			<For each={ids}>
				{(id) => (
					<button type="button" role="radio" class="swatch tap" aria-checked={settings().palette === id} tabIndex={settings().palette === id ? 0 : -1} onClick={() => changeSettings({ palette: id })}>
						<Swatch of={palettes[id]} />
						<span class={`swatch-name clip ${settings().palette === id ? "label" : "small soft"}`}>{say(`palette_${id}`)}</span>
					</button>
				)}
			</For>
		</div>
	);
	return (
		<div class="colors" role="radiogroup" aria-label={say("colors")} ref={group} onKeyDown={(e) => arrows(e, group)}>
			<p class="row">{say("colors")}</p>
			{swatches(PALETTES.filter(plain))}
			<p class="colors-flags small soft">{say("flags")}</p>
			{swatches(PALETTES.filter((id) => !plain(id)))}
		</div>
	);
}

/** A theme as it is picked: a flag as it is flown, or the two colors of a plain one. */
function Swatch(p: { of: Palette }) {
	const stripes = () => p.of.flag;
	return (
		<Show
			when={stripes().length > 0}
			fallback={
				<svg class="swatch-look" viewBox="0 0 52 36" width="52" height="36" aria-hidden="true">
					<circle cx="22" cy="18" r="16" fill={p.of.accent} />
					<circle cx="39" cy="25" r="10" class="swatch-gap" />
					<circle cx="39" cy="25" r="8" fill={p.of.signal} />
				</svg>
			}
		>
			<svg class="swatch-look" viewBox="0 0 52 36" width="52" height="36" aria-hidden="true">
				<clipPath id={`swatch-${p.of.id}`}>
					<rect width="52" height="36" rx="6" />
				</clipPath>
				<g clip-path={`url(#swatch-${p.of.id})`}>
					<For each={stripes()}>{(stripe, i) => <rect y={(i() * 36) / stripes().length} width="52" height={36 / stripes().length + 1} fill={stripe} />}</For>
					<Show when={p.of.ring}>{(ring) => <circle cx="26" cy="18" r={36 * 0.27} fill="none" stroke={ring()} stroke-width={36 * 0.1} />}</Show>
				</g>
				<rect x="0.5" y="0.5" width="51" height="35" rx="5.5" class="swatch-edge" />
			</svg>
		</Show>
	);
}

/** Where the phone stands: seen here, waited for, or not shown. */
function PhoneRow() {
	const p = phone;
	return (
		<Show when={p() !== undefined}>
			<ListRow
				title={say("phone_live")}
				lead={<IconDisc icon={icons.Live} look={p() && isLive(p()!) ? "kept" : "soft"} />}
				under={<Under lines={2}>{p() === null ? say("phone_none") : p()!.last ? ageOf(p()!) : say("phone_waiting")}</Under>}
				trailing={<Show when={p()?.last}><Forward /></Show>}
				{...(p()?.last ? { onClick: openPhone } : {})}
			/>
		</Show>
	);
}

/** What keeps the saved places from being read or kept, and what to do about it. */
export function VaultNotice() {
	const why = () => {
		const s = vaultState();
		return s.is === "failed" ? s.failure : null;
	};
	return (
		<Switch>
			<Match when={vaultState().is === "locked"}>
				<Notice class="vault-notice" text={say("locked")} icon={icons.Lock} action={say("sign_out")} onAction={() => void signOut()} />
			</Match>
			<Match when={vaultState().is === "other"}>
				<Notice class="vault-notice" text={say("other_password")} icon={icons.Key} />
			</Match>
			<Match when={unsaved() && why()}>{(f) => <Notice class="vault-notice" text={say("not_saved", small(failureText(f())))} icon={icons.Offline} action={say("retry")} onAction={() => void syncVault()} />}</Match>
		</Switch>
	);
}

// ----- services and their allowances -----

const PRODUCT: Record<string, Text> = {
	MapboxMaps: "use_maps", MapboxSearch: "use_search", HereSearch: "use_search", TomTomSearch: "use_search",
	MapboxGeocoding: "use_addresses", HereGeocoding: "use_addresses", TomTomGeocoding: "use_addresses",
	EsriGeocoding: "use_search_addresses", MapboxDetails: "use_details", MapboxRatings: "use_ratings",
	MapboxDirections: "use_routes", TomTomRoutes: "use_routes", EsriRoutes: "use_routes", Valhalla: "use_routes", HereRoutes: "use_routes", HereRoutesNoTraffic: "use_routes",
	MapboxIsochrone: "use_reach", MapboxAround: "use_around", HereSuggest: "use_suggestions", HereImport: "use_tolls",
	MapboxTiles: "use_tiles", HereTiles: "use_tiles", TomTomTiles: "use_tiles", EsriTiles: "use_tiles", TomTomIncidents: "use_incidents", TomTomTraffic: "use_traffic", EsriElevation: "use_elevation",
	Transitous: "use_transit", HereTransit: "use_transit", Overpass: "use_indoor", TripadvisorContent: "reviews", YelpReviews: "reviews", AccuWeather: "weather", Grok: "use_assistant",
};

export const UsageHead = () => <TitleHead title={say("services")} under={say("this_month")} onClose={back} />;

export function UsageBody(p: { of: UsagePanel }) {
	const sources = (all: Used[]) => [...new Set(all.map((u) => u.source))];
	const keyless = (source: string) => {
		const door = source.toLowerCase();
		return ["mapbox", "here", "tomtom", "esri"].includes(door) && mapAccess() !== null && !mapAccess()!.services.some((s) => s === door);
	};
	return (
		<>
			<p class="yours-text small soft">{say(site.public ? "open_share" : "web_share")}</p>
			{/* Where everyone sees what the site may ask is where helping it ask more is offered. */}
			<Show when={site.public && site.funding}>
				<div class="yours-buttons">
					<Out to={site.funding} text="support_site" />
				</div>
			</Show>
			<Switch>
				<Match when={p.of.used.state === "busy"}>
					<WaitingRows count={5} />
				</Match>
				<Match when={p.of.used.state === "failed" && p.of.used}>{(f) => <Notice class="notice-first" text={failureText(f().failure)} icon={icons.Offline} action={say("retry")} onAction={() => void loadUsage(p.of)} />}</Match>
				<Match when={p.of.used.state === "ready" && p.of.used.value}>
					{(all) => (
						<For each={sources(all())}>
							{(source) => (
								<>
									<Heading text={source} class="yours-head">
										<Show when={keyless(source)}>
											<span class="small no-key">{say("failure_no_key")}</span>
										</Show>
									</Heading>
									<For each={all().filter((u) => u.source === source)}>{(u) => <Counter of={u} />}</For>
								</>
							)}
						</For>
					)}
				</Match>
			</Switch>
		</>
	);
}

function Counter(p: { of: Used }) {
	const share = () => (p.of.cap === null ? null : p.of.used / p.of.cap);
	const near = () => (share() ?? 0) > 0.8;
	const n = (value: number) => format().count(value);
	return (
		<div class="counter">
			<p class="counter-words">
				<span class="body">
					{p.of.product === "MapboxMaps" && site.public ? say("use_maps_open") : PRODUCT[p.of.product] ? say(PRODUCT[p.of.product]!) : p.of.product}
					{p.of.once ? ` · ${say("in_all")}` : ""}
				</span>
				<span class="figures soft" data-late={near() ? "" : undefined}>
					{p.of.cap === null ? n(p.of.used) : `${n(p.of.used)} / ${n(p.of.cap)}`}
				</span>
			</p>
			<Show when={share() !== null}>
				<div class="counter-track">
					<Show when={p.of.used > 0}>
						<div class="counter-bar" data-late={near() ? "" : undefined} style={{ width: `${Math.min(1, Math.max(0.012, share()!)) * 100}%` }} />
					</Show>
				</div>
			</Show>
		</div>
	);
}

// ----- who may come in -----

export const DevicesHead = () => <TitleHead title={say("devices")} onClose={back} />;

/** `Chrome · macOS`, from what a browser says of itself. */
function browserName(agent: string): string {
	const one = (names: [RegExp, string][]) => names.find(([pattern]) => pattern.test(agent))?.[1];
	const name = one([[/Edg\//, "Edge"], [/Firefox\//, "Firefox"], [/OPR\//, "Opera"], [/Chrome\//, "Chrome"], [/Safari\//, "Safari"]]);
	const system = one([[/Android/, "Android"], [/iPhone|iPad/, "iOS"], [/Mac OS X/, "macOS"], [/Windows/, "Windows"], [/Linux|CrOS/, "Linux"]]);
	return [name, system].filter(Boolean).join(" · ") || agent.slice(0, 40) || "?";
}

export function DevicesBody(p: { of: DevicesPanel }) {
	const [asking, setAsking] = createSignal<Device | null>(null);
	const day = (at: number) => new Intl.DateTimeFormat(locale(), { dateStyle: "medium" }).format(at);
	const about = (d: Device) => [say("linked_on", day(d.createdAt)), d.lastUsedAt === null ? say("never_used") : say("last_used", small(age(d.lastUsedAt)))].join(" · ");
	const failed = () => (p.of.devices.state === "failed" ? p.of.devices.failure : p.of.browsers.state === "failed" ? p.of.browsers.failure : null);
	const devices = () => (p.of.devices.state === "ready" ? p.of.devices.value : []);
	const browsers = () => (p.of.browsers.state === "ready" ? [...p.of.browsers.value].sort((a, b) => Number(b.current) - Number(a.current) || b.lastUsedAt - a.lastUsedAt) : []);
	return (
		<>
			<Show when={p.of.devices.state === "busy"}>
				<WaitingRows count={2} />
			</Show>
			<Show when={failed()}>{(f) => <Notice class="notice-first" text={failureText(f())} icon={icons.Offline} action={say("retry")} onAction={() => void loadDevices(p.of)} />}</Show>
			<Show when={p.of.devices.state === "ready" && devices().length === 0}>
				<Notice class="notice-first" text={say("devices_none")} icon={icons.Phone2} />
			</Show>
			<For each={devices()}>
				{(d) => <ListRow title={d.name} lead={<IconDisc icon={icons.Phone2} />} under={<Under lines={2}>{about(d)}</Under>} trailing={<button type="button" class="row-word label tap" onClick={() => setAsking(d)}>{say("unlink")}</button>} />}
			</For>
			<Show when={browsers().length > 0}>
				<Heading text={say("sessions")} class="yours-head" />
				<For each={browsers()}>
					{(b: Browser) => (
						<ListRow
							title={b.current ? say("this_browser") : browserName(b.agent)}
							lead={<IconDisc icon={icons.Globe} look={b.current ? "action" : "quiet"} />}
							under={<Under>{b.current ? browserName(b.agent) : say("last_used", small(age(b.lastUsedAt)))}</Under>}
							trailing={<Show when={!b.current}><DiscButton icon={icons.Close} label={say("close_browser")} size={28} onClick={() => void unlink(p.of, "sessions", b.id)} /></Show>}
						/>
					)}
				</For>
			</Show>
			<Show when={asking()}>
				{(d) => (
					<Dialog
						title={d().name}
						onClose={() => setAsking(null)}
						actions={
							<>
								<DialogButton text={say("cancel")} onClick={() => setAsking(null)} />
								<DialogButton
									text={say("unlink")}
									grave
									onClick={() => {
										void unlink(p.of, "devices", d().id);
										setAsking(null);
									}}
								/>
							</>
						}
					>
						<p class="body dialog-text">{say("unlink_sure")}</p>
					</Dialog>
				)}
			</Show>
		</>
	);
}

// ----- saved places -----

export function SavedHead() {
	let file!: HTMLInputElement;
	return (
		<TitleHead title={say("saved_places")} onClose={back}>
			<input
				ref={file}
				type="file"
				accept=".json,.gpx,.geojson,application/json,application/gpx+xml,application/geo+json"
				hidden
				onChange={(e) => {
					const chosen = e.currentTarget.files?.[0];
					e.currentTarget.value = "";
					if (chosen) void importFile(chosen);
				}}
			/>
			<Menu
				end
				items={[
					{ text: say("import_file"), icon: icons.Import, onClick: () => file.click() },
					{ text: say("export_json"), icon: icons.Export, onClick: () => exportFile("json") },
					{ text: say("export_gpx"), icon: icons.Export, onClick: () => exportFile("gpx") },
					{ text: say("export_geojson"), icon: icons.Export, onClick: () => exportFile("geojson") },
				]}
				button={(open, isOpen) => <DiscButton icon={icons.More} label={say("more")} expanded={isOpen()} onClick={open} />}
			/>
		</TitleHead>
	);
}

export function SavedBody() {
	const [editing, setEditing] = createSignal<SavedPlace | null>(null);
	const sorted = () => [...saved()].sort((a, b) => ROLES.indexOf(a.role) - ROLES.indexOf(b.role) || b.created - a.created);
	const about = (p: SavedPlace) => {
		const away = distanceTo(p.position);
		return [away === null ? null : String(format().distance(away)), p.where].filter(Boolean).join(" · ");
	};
	return (
		<>
			<VaultNotice />
			<Show when={saved().length > 0 || vaultState().is === "opening"} fallback={<Show when={vaultState().is === "open" || vaultState().is === "failed"}><Notice class="saved-none" text={say("no_saved")} icon={icons.Star} /></Show>}>
				<For each={sorted()}>
					{(p) => (
						<ListRow
							title={p.name}
							lead={<RoleDisc role={p.role} kind={p.kind} />}
							under={<Under>{about(p)}</Under>}
							onClick={() => openSaved(p)}
							beside={<DiscButton class="saved-edit" icon={icons.Edit} label={`${say("edit")} ${p.name}`} look="plain" onClick={() => setEditing(p)} />}
						/>
					)}
				</For>
			</Show>
			<Show when={editing()}>{(p) => <EditPlace of={p()} onClose={() => setEditing(null)} />}</Show>
		</>
	);
}

function EditPlace(p: { of: SavedPlace; onClose: () => void }) {
	const [name, setName] = createSignal(p.of.name);
	const done = () => {
		const given = name().trim();
		if (given !== "" && given !== p.of.name) savePlace({ ...p.of, name: given });
		p.onClose();
	};
	return (
		<Dialog
			title={say("edit")}
			onClose={() => p.onClose()}
			actions={
				<>
					<DialogButton
						text={say("delete")}
						grave
						onClick={() => {
							removePlace(p.of.id);
							p.onClose();
						}}
					/>
					<DialogButton text={say("done")} onClick={done} />
				</>
			}
		>
			<input
				class="dialog-name row"
				type="text"
				value={name()}
				aria-label={say("name")}
				autocomplete="off"
				ref={(field) => setTimeout(() => field.select())}
				onInput={(e) => setName(e.currentTarget.value)}
				onKeyDown={(e) => {
					if (e.key !== "Enter") return;
					e.preventDefault();
					done();
				}}
			/>
		</Dialog>
	);
}

// ----- an incident -----

const INCIDENT: Record<string, Text> = {
	accident: "incident_accident", roadWorks: "incident_works", construction: "incident_works", roadClosed: "incident_closed", road_closure: "incident_closed", laneClosed: "incident_lane", lane_restriction: "incident_lane",
	jam: "incident_jam", congestion: "incident_jam", brokenDownVehicle: "incident_breakdown", disabled_vehicle: "incident_breakdown",
	fog: "incident_weather", rain: "incident_weather", ice: "incident_weather", wind: "incident_weather", flooding: "incident_weather", weather: "incident_weather",
};

export const IncidentHead = (p: { of: IncidentPanel }) => <TitleHead title={say(INCIDENT[p.of.incident.kind] ?? "incident_other")} under={p.of.incident.road ?? null} onClose={back} />;

export function IncidentBody(p: { of: IncidentPanel }) {
	const i = () => p.of.incident;
	return (
		<div class="incident">
			<Show when={i().text}>
				<p class="body">{i().text}</p>
			</Show>
			<Show when={(i().delayS ?? 0) >= 60}>
				<p class="strong incident-delay">{say("delay_of", duration(i().delayS!))}</p>
			</Show>
			<Show when={i().until}>{(until) => <p class="body soft">{say("until_date", new Intl.DateTimeFormat(locale(), { dateStyle: "medium", timeStyle: "short" }).format(until()))}</p>}</Show>
			<p class="small soft">TomTom</p>
		</div>
	);
}
