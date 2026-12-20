import { createMemo, createSignal, For, Match, Show, Switch } from "solid-js";
import { sendRoute } from "../model/pairing.ts";
import { shareRoute } from "../model/spots.ts";
import * as icons from "../../shared/generated/icons.ts";
import { hm, minutes } from "../core/format.ts";
import { decimal } from "../core/latlon.ts";
import { SERVICES, type Service } from "../core/place.ts";
import { MODES, type Route, type Router, routerLabel, routerService, type TravelMode } from "../core/route.ts";
import type { Avoid, Timing } from "../data/directions.ts";
import { ofMode } from "../generated/kinds.ts";
import { addStop, choose, compute, openSteps, removeStop, setAvoid, setMode, setTiming, showStep, swap } from "../model/directions.ts";
import { openSearch } from "../model/search.ts";
import { back } from "../model/stack.ts";
import { chosenRoute, type DirectionsPanel, type RouteStop, shownRoutes, type StepsPanel } from "../panels.ts";
import type { Load } from "../state/observed.ts";
import { linked } from "../state/pairing.ts";
import { permission } from "../state/position.ts";
import { AVOIDS, settings } from "../state/settings.ts";
import { count, dayName, failureText, format, locale, modeName, say, type Text } from "../words.ts";
import { HillChart } from "./charts.tsx";
import { age, duration, now } from "./clock.ts";
import { arrows, Choice, DiscButton, Stripes, GoButton, Icon, Notice, Rule, TitleHead, WaitingRows } from "./components.tsx";
import { ManeuverGlyph } from "./glyphs.tsx";
import { Dialog, DialogButton, Menu } from "./menu.tsx";
import { Awareness, EmissionLine, EmissionsCredit, Greener, listGrams } from "./emissions.tsx";
import { TopoAsk } from "./ask.tsx";
import { TripDetail, TripRow } from "./trips.tsx";
import { ArrivalSky } from "./weather.tsx";

/** The way from one place to another: four ways to go, and what each service thinks of them (ui/DirectionsUi.kt). */

export const DirectionsHead = (p: { of: DirectionsPanel }) => (
	<>
		<TitleHead title={say("directions")} onClose={back}>
			<Show when={chosenRoute(p.of)}>
				<Show when={linked()}>
					<DiscButton icon={icons.Device} label={say("send_to_phone")} onClick={() => void sendRoute(p.of)} />
				</Show>
				<DiscButton icon={icons.Share} label={say("share")} onClick={() => void shareRoute(p.of)} />
			</Show>
		</TitleHead>
		<Modes of={p.of} />
	</>
);

function told(load: Load<Route[]> | undefined): string {
	if (!load) return "\u00a0";
	if (load.state === "busy") return "…";
	const first = load.state === "ready" ? load.value[0] : undefined;
	return first ? duration(first.durationS) : "–";
}

/** The four ways to go, each with how long it takes. */
function Modes(p: { of: DirectionsPanel }) {
	let track!: HTMLDivElement;
	return (
		<div class="modes" role="radiogroup" aria-label={say("directions")} ref={track} onKeyDown={(e) => arrows(e, track)}>
			<For each={MODES}>
				{(mode: TravelMode) => (
					<button
						type="button"
						role="radio"
						class="mode tap"
						aria-checked={p.of.mode === mode}
						tabIndex={p.of.mode === mode ? 0 : -1}
						aria-label={`${modeName(mode)} ${told(p.of.routes[mode])}`}
						title={modeName(mode)}
						onClick={() => setMode(p.of, mode)}
					>
						<Icon of={ofMode[mode]} size={23} />
						<span class="small mode-time">{told(p.of.routes[mode])}</span>
					</button>
				)}
			</For>
		</div>
	);
}

export function DirectionsBody(p: { of: DirectionsPanel }) {
	const load = () => p.of.routes[p.of.mode];
	const routes = () => shownRoutes(p.of);
	const emitted = createMemo(() => listGrams(routes(), settings().car));
	const hills = () => (p.of.profile?.profile && p.of.profile.route === chosenRoute(p.of) ? p.of.profile.profile : null);
	const climb = () => say("climb", String(format().elevation(hills()!.climb)), String(format().elevation(hills()!.descent)));
	const reason = (f: Extract<Load<Route[]>, { state: "failed" }>["failure"]) =>
		f === "Forbidden" && p.of.stops.some((s) => s && !s.position) ? say(permission() === "refused" ? "allow_refused" : "allow_location_route") : f === "NotFound" ? say(p.of.mode === "Transit" ? "no_transit" : "no_route") : failureText(f);
	return (
		<>
			<Stops of={p.of} />
			<Options of={p.of} />
			<Switch>
				<Match when={load()?.state === "busy"}>
					<div class="routes-waiting">
						<WaitingRows count={3} />
					</div>
				</Match>
				<Match when={load()?.state === "failed" && (load() as Extract<Load<Route[]>, { state: "failed" }>)}>
					{(f) => <Notice class="routes-failed" text={reason(f().failure)} icon={f().failure === "NotFound" ? icons.Info : icons.Offline} action={say("retry")} onAction={() => void compute(p.of)} />}
				</Match>
				<Match when={routes()[0]}>
					{(first) => (
						<>
							<Show when={p.of.mode === "Drive"}>
								<Greener of={p.of} car={settings().car} />
							</Show>
							<For each={routes()}>
								{(route, i) => (
									<>
										<Show when={i() > 0}>
											<Rule />
										</Show>
										<Show when={route.mode === "Transit"} fallback={<RouteRow of={p.of} route={route} index={i()} grams={emitted().grams[i()] ?? null} least={emitted().least === i()} />}>
											<TripRow of={p.of} route={route} index={i()} grams={emitted().grams[i()] ?? null} least={emitted().least === i()} />
										</Show>
									</>
								)}
							</For>
							<ArrivalSky of={p.of} />
							<Show when={p.of.mode === "Drive"}>
								<Awareness of={p.of} car={settings().car} />
							</Show>
							<Show when={p.of.stops.at(-1)?.name}>{(to) => <TopoAsk questions={[say("ask_q_compare", to()), say("ask_q_leave", to())]} />}</Show>
							<Show when={routersOf(shownRoutes(p.of)).length > 1}>
								<Opinions route={chosenRoute(p.of) ?? first()} ways={shownRoutes(p.of)} />
							</Show>
							<Show when={hills()}>
								{(profile) => (
									<div class="hills">
										<div class="hills-head">
											<h2 class="heading">{say("hills")}</h2>
											<span class="figures soft hills-climb">{climb()}</span>
										</div>
										<HillChart of={profile()} described={`${say("hills")} : ${climb()}`} />
									</div>
								)}
							</Show>
							<Credit routers={routersOf(shownRoutes(p.of))} asked={p.of.asked[p.of.mode]} />
							<EmissionsCredit of={p.of} />
						</>
					)}
				</Match>
			</Switch>
		</>
	);
}

/** Who computed what is shown, as the services ask to be named. */
function Credit(p: { routers: Router[]; asked: number | undefined }) {
	const more = (): string =>
		[p.routers.includes("Mapbox") ? "© Mapbox © OpenStreetMap" : p.routers.includes("Valhalla") ? "© OpenStreetMap" : null, p.routers.includes("Transitous") ? "transitous.org/sources" : null]
			.filter(Boolean)
			.map((t) => ` · ${t}`)
			.join("");
	return (
		<p class="routes-by small soft">
			{say("routes_by", p.routers.map((r) => routerLabel[r]).join(", "))}
			{more()}
			{p.asked ? ` · ${age(p.asked)}` : ""}
		</p>
	);
}

/** The services that answered, in the order of their stripes, then the others. */
const ROUTERS: Router[] = ["Mapbox", "Here", "TomTom", "Esri", "Valhalla", "Transitous"];
const routersOf = (ways: Route[]): Router[] => ROUTERS.filter((r) => ways.some((w) => (w.said ?? []).some((e) => e.router === r)));
const servicesOf = (said: Route["said"]): Service[] => SERVICES.filter((s) => (said ?? []).some((e) => routerService(e.router) === s));

const nameOf = (s: RouteStop | null): string => (s === null ? say("choose_place") : (s.name ?? (s.position ? decimal(s.position) : say("my_position"))));

function Stops(p: { of: DirectionsPanel }) {
	const last = () => p.of.stops.length - 1;
	return (
		<div class="stops">
			<div class="stops-list">
				<For each={p.of.stops}>
					{(stop, i) => (
						<>
							<Show when={i() > 0}>
								<Rule from={46} through />
							</Show>
							<div class="stop">
								<button type="button" class="stop-name tap" onClick={() => openSearch({ for: "stop", directions: p.of, index: i() })}>
									<span class="stop-mark" data-end={i() === 0 ? "" : undefined}>
										<Show when={i() === last()} fallback={<span class="stop-dot" />}>
											<Icon of={icons.Pin} size={18} />
										</Show>
									</span>
									<span class="row clip" data-missing={stop === null ? "" : undefined}>
										{nameOf(stop)}
									</span>
								</button>
								<Show when={p.of.stops.length > 2}>
									<DiscButton icon={icons.Close} label={say("remove")} look="plain" size={28} onClick={() => removeStop(p.of, i())} />
								</Show>
							</div>
						</>
					)}
				</For>
				<Show when={p.of.mode !== "Transit" && p.of.stops.length < 8}>
					<Rule from={46} through />
					<button type="button" class="stop-name stop-add tap" onClick={() => addStop(p.of)}>
						<span class="stop-mark">
							<Icon of={icons.Plus} size={16} />
						</span>
						<span class="row">{say("add_stop")}</span>
					</button>
				</Show>
			</div>
			<Show when={p.of.stops.length === 2}>
				<DiscButton class="stops-swap" icon={icons.Swap} label={say("swap")} look="card" onClick={() => swap(p.of)} />
			</Show>
		</div>
	);
}

/** `18:30`, with the day when it is not today. */
function moment(at: number): string {
	const day = new Date(at);
	return day.toDateString() === new Date(now()).toDateString() ? hm(at) : `${dayName(day.getDay() || 7, "short")} ${hm(at)}`;
}

const AVOID: Record<Avoid, Text> = { Tolls: "avoid_tolls", Motorways: "avoid_motorways", Ferries: "avoid_ferries" };

function Options(p: { of: DirectionsPanel }) {
	const [picking, setPicking] = createSignal<"depart" | "arrive" | null>(null);
	const avoid = () => settings().avoid;
	const when = () => {
		const t = p.of.timing;
		return t.when === "now" ? say("leave_now") : say(t.when === "depart" ? "leave_at" : "arrive_by", moment(t.at));
	};
	return (
		<div class="choices options">
			<Menu
				items={[
					{ text: say("leave_now"), onClick: () => setTiming(p.of, { when: "now" }) },
					{ text: say("leave_later"), onClick: () => setPicking("depart") },
					{ text: say("arrive_before"), onClick: () => setPicking("arrive") },
				]}
				button={(open, isOpen) => <Choice text={when()} on={p.of.timing.when !== "now"} icon={icons.Clock} menu expanded={isOpen()} onClick={open} />}
			/>
			<Show when={p.of.mode !== "Transit"}>
				<Menu
					items={AVOIDS.filter((a) => p.of.mode === "Drive" || a === "Ferries").map((a) => ({
						text: say(AVOID[a]),
						on: avoid().includes(a),
						onClick: () => setAvoid(p.of, avoid().includes(a) ? avoid().filter((b) => b !== a) : [...avoid(), a]),
					}))}
					button={(open, isOpen) => <Choice text={avoid().length === 0 ? say("avoid") : say("avoiding", avoid().length)} on={avoid().length > 0} icon={icons.Filter} menu expanded={isOpen()} onClick={open} />}
				/>
			</Show>
			<Show when={picking()}>
				{(kind) => (
					<MomentPicker
						kind={kind()}
						onClose={() => setPicking(null)}
						onPick={(at) => {
							setPicking(null);
							setTiming(p.of, { when: kind(), at } as Timing);
						}}
					/>
				)}
			</Show>
		</div>
	);
}

/** A day of the coming week, and a time of it. */
function MomentPicker(p: { kind: "depart" | "arrive"; onClose: () => void; onPick: (at: number) => void }) {
	const soon = new Date(Date.now() + 15 * 60_000);
	const [day, setDay] = createSignal(0);
	const [time, setTime] = createSignal(`${String(soon.getHours()).padStart(2, "0")}:${String(Math.floor(soon.getMinutes() / 5) * 5).padStart(2, "0")}`);
	const on = (days: number) => {
		const d = new Date();
		d.setDate(d.getDate() + days);
		return d;
	};
	const named = (days: number) => {
		const d = on(days);
		return days === 0 ? say("today") : days === 1 ? say("tomorrow") : new Intl.DateTimeFormat(locale(), { weekday: "short", day: "numeric" }).format(d);
	};
	const pick = () => {
		const [h, m] = time().split(":").map(Number);
		const at = on(day());
		at.setHours(h ?? 0, m ?? 0, 0, 0);
		p.onPick(at.getTime());
	};
	return (
		<Dialog title={say(p.kind === "arrive" ? "arrive_before" : "leave_later")} onClose={() => p.onClose()} actions={<><DialogButton text={say("cancel")} onClick={() => p.onClose()} /><DialogButton text={say("done")} onClick={pick} /></>}>
			<div class="choices dialog-days" role="group" aria-label={say("choose_day")}>
				<For each={[0, 1, 2, 3, 4, 5, 6]}>{(d) => <Choice text={named(d)} on={day() === d} onClick={() => setDay(d)} />}</For>
			</div>
			<input class="dialog-time number" type="time" step="300" value={time()} aria-label={say("choose_time")} onInput={(e) => e.currentTarget.value && setTime(e.currentTarget.value)} />
		</Dialog>
	);
}

// ----- a route -----

function RouteRow(p: { of: DirectionsPanel; route: Route; index: number; grams: number | null; least: boolean }) {
	const on = () => p.of.chosen === p.index;
	const timing = () => {
		const { timing: t } = p.of;
		const ms = p.route.durationS * 1000;
		return t.when === "arrive" ? say("leave_before", hm(t.at - ms)) : say("arrival_at", hm((t.when === "depart" ? t.at : now()) + ms));
	};
	// Who gives this way, and who gives others: the stripes, once more than one service answered.
	const stripes = createMemo(() => {
		const answered = servicesOf(shownRoutes(p.of).flatMap((r) => r.said ?? []));
		if (answered.length < 2) return null;
		const near = servicesOf(p.route.said);
		return { near, far: answered.filter((s) => !near.includes(s)) };
	});
	return (
		<div class="route" data-chosen={on() && shownRoutes(p.of).length > 1 ? "" : undefined}>
			<button type="button" class="route-words tap" aria-pressed={on()} onClick={() => (on() ? openSteps(p.of) : choose(p.of, p.index))}>
				<span class="route-time">
					<span class="number">{duration(p.route.durationS)}</span>
					<Show when={stripes()}>{(f) => <Stripes agree={f().near} differ={f().far} />}</Show>
				</span>
				<span class="body clip route-line">
					{String(format().distance(p.route.distanceM))} · {timing()}
				</span>
				<Show when={p.route.quiet}>
					<span class="small clip route-line route-quiet">
						<Icon of={icons.Leaf} size={14} />
						{say("bike_quiet")}
					</span>
				</Show>
				<Show when={p.route.summary}>{(roads) => <span class="small soft clip route-line">{say("via", roads())}</span>}</Show>
				<Conditions of={p.route} />
				<EmissionLine grams={p.grams} least={p.least} />
			</button>
			<Show when={on()}>
				<GoButton text={say("steps")} onClick={() => openSteps(p.of)} />
			</Show>
		</div>
	);
}

/** Traffic, tolls, ferries and incidents of a route, in words. */
function Conditions(p: { of: Route }) {
	const traffic = (): [string, "open" | "late" | "closed"] | null => {
		const r = p.of;
		if (r.mode !== "Drive" || r.congestion.length === 0) return null;
		const late = r.typicalS == null ? 0 : r.durationS - r.typicalS;
		const jammed = r.congestion.filter((s) => s.value === "Heavy" || s.value === "Severe").reduce((n, s) => n + s.to - s.from, 0);
		if (late > 240) return [say("traffic_slower", minutes(late)), "closed"];
		if (late < -240) return [say("traffic_faster", minutes(-late)), "open"];
		return jammed > r.geometry.length / 20 ? [say("traffic_some"), "late"] : [say("traffic_usual"), "open"];
	};
	const more = () => {
		const r = p.of;
		const price = r.toll ? `${format().decimal(r.toll.amount, 2)} ${r.toll.currency === "EUR" ? "€" : r.toll.currency}` : null;
		return [price ? say("toll_of", price) : r.hasToll ? say("toll") : null, r.hasFerry ? say("ferry") : null, r.incidents.length > 0 ? count("incidents", r.incidents.length) : null].filter(Boolean).join(" · ");
	};
	return (
		<Show when={traffic() || more()}>
			<span class="small conditions">
				<Show when={traffic()}>
					{(t) => (
						<span class="state" data-look={t()[1]}>
							{t()[0]}
						</span>
					)}
				</Show>
				{traffic() && more() ? " · " : ""}
				{more()}
			</span>
		</Show>
	);
}

const sameTime = (r: Route, seconds: number) => Math.abs(seconds - r.durationS) <= Math.max(180, r.durationS * 0.15);

/**
 * The way looked at, as each service times it: those that give it, with their time; those that give another, with the time
 * of their quickest, in the color of what differs.
 */
function Opinions(p: { route: Route; ways: Route[] }) {
	const rows = createMemo(() =>
		routersOf(p.ways).flatMap((router) => {
			const own = (p.route.said ?? []).find((e) => e.router === router);
			const theirs = p.ways.flatMap((w) => (w.said ?? []).filter((e) => e.router === router));
			const eta = own ?? theirs.reduce<(typeof theirs)[number] | undefined>((a, b) => (!a || b.durationS < a.durationS ? b : a), undefined);
			return eta ? [{ router, eta, own: own !== undefined }] : [];
		}),
	);
	return (
		<div class="opinions">
			<h2 class="heading">{say("others_say")}</h2>
			<For each={rows()}>
				{(row) => {
					const service = routerService(row.router);
					return (
						<div class="opinion">
							{/* Valhalla and Transitous have no stripe of their own: an empty frame of the same size. */}
							<Show when={service} fallback={<span class="stripes-blank" aria-hidden="true" />}>
								{(s) => <Stripes agree={[s()]} silent />}
							</Show>
							<span class="label opinion-who">{routerLabel[row.router]}</span>
							<span class="figures opinion-time" data-late={row.own && sameTime(p.route, row.eta.durationS) ? undefined : ""}>
								{duration(row.eta.durationS)}
							</span>
							<span class="figures opinion-way" data-late={row.own ? undefined : ""}>
								{String(format().distance(row.eta.distanceM))}
							</span>
							<Show when={!row.own}>
								<span class="small opinion-other">{say("other_way")}</span>
							</Show>
						</div>
					);
				}}
			</For>
		</div>
	);
}

// ----- steps -----

export function StepsHead(p: { of: StepsPanel }) {
	const route = () => chosenRoute(p.of.directions);
	const under = () => {
		const r = route();
		return r ? `${format().distance(r.distanceM)} · ${nameOf(p.of.directions.stops.at(-1) ?? null)}` : null;
	};
	return <TitleHead title={route() ? duration(route()!.durationS) : say("steps")} under={under()} onClose={back} />;
}

export const StepsBody = (p: { of: StepsPanel }) => (
	<Show when={chosenRoute(p.of.directions)}>
		{(route) => (
			<Show when={route().mode !== "Transit"} fallback={<TripDetail of={route()} />}>
				<ol>
					<For each={route().steps}>
						{(step, i) => (
							<li>
								<Show when={i() > 0}>
									<Rule from={72} />
								</Show>
								<button type="button" class="step tap" onClick={() => showStep(step.at)}>
									<ManeuverGlyph of={step.maneuver} size={38} />
									<span class="list-words">
										<span class="row">{step.instruction}</span>
										<Show when={step.distanceM > 0}>
											<span class="figures soft">{String(format().distance(step.distanceM))}</span>
										</Show>
									</span>
								</button>
							</li>
						)}
					</For>
				</ol>
				<Show when={route().notices.length > 0}>
					<Notice class="steps-notices" text={route().notices.join("\n")} />
				</Show>
			</Show>
		)}
	</Show>
);
