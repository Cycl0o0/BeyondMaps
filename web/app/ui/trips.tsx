import { createSignal, For, Match, Show, Switch } from "solid-js";
import { TopoAsk } from "./ask.tsx";
import * as icons from "../../shared/generated/icons.ts";
import { hm, minutes } from "../core/format.ts";
import { quick } from "../core/geodesy.ts";
import { isWalk, type Leg, legDelay, legSeconds, type Route, type StopVisit, transitKind } from "../core/route.ts";
import { choose, directionsTo, openSteps, showLine, showStep } from "../model/directions.ts";
import { lines } from "../model/home.ts";
import { back } from "../model/stack.ts";
import { openAlerts, openRun, retryStop } from "../model/transit.ts";
import type { DirectionsPanel, LineBoard, RunPanel, StopPanel } from "../panels.ts";
import { distanceTo } from "../state/position.ts";
import { count, failureText, format, say } from "../words.ts";
import { departureDelay } from "../core/route.ts";
import { AlertLine, here } from "./alerts.tsx";
import { TripBar } from "./charts.tsx";
import { age, duration, minutesTo, now } from "./clock.ts";
import { DiscButton, Icon, LineBadge, Notice, Rule, TitleHead, WaitingRows } from "./components.tsx";
import { coming, Live, Minutes } from "./lines.tsx";
import { EmissionLine } from "./emissions.tsx";

/** Public transport: trips, the departures of a stop, the run of a vehicle (ui/TransitUi.kt). */

/** A trip in the list: its times, its lines, and its parts drawn to the scale of their minutes. */
export function TripRow(p: { of: DirectionsPanel; route: Route; index: number; grams?: number | null; least?: boolean }) {
	const r = () => p.route;
	const ride = () => r().legs.find((l) => !isWalk(l));
	const cancelled = () => r().legs.some((l) => l.cancelled);
	const parts = () => r().legs.filter((l) => !isWalk(l) || legSeconds(l) >= 90);
	const leaves = (l: Leg) => {
		const m = minutesTo(l.departure);
		return m <= 0 ? say("now") : m < 60 ? say("in_minutes", m) : hm(l.departure);
	};
	const open = () => {
		if (p.of.chosen !== p.index) choose(p.of, p.index);
		openSteps(p.of);
	};
	return (
		<button type="button" class="trip tap" data-chosen={p.of.chosen === p.index ? "" : undefined} onClick={open}>
			<span class="trip-head">
				<span class="trip-times">
					<span class="number" data-cancelled={cancelled() ? "" : undefined}>
						{duration(r().durationS)}
					</span>
					<span class="figures">
						{hm(r().departure ?? 0)} – {hm(r().arrival ?? 0)}
					</span>
				</span>
				<Show when={p.of.timing.when === "now" && ride()}>
					{(l) => (
						<span class="trip-next">
							<Show when={!cancelled()} fallback={<span class="label cancelled-word">{say("cancelled")}</span>}>
								<span class="strong minutes-line">
									<Show when={l().realtime}>
										<Live late={legDelay(l())} size={15} />
									</Show>
									{leaves(l())}
								</span>
							</Show>
							<span class="small soft clip trip-from">{l().from.name}</span>
						</span>
					)}
				</Show>
			</span>
			<span class="trip-lines">
				<For each={parts()}>
					{(leg, i) => (
						<>
							<Show when={i() > 0}>
								<Icon of={icons.Forward} size={11} class="soft" />
							</Show>
							<Show when={isWalk(leg)} fallback={<LineBadge line={leg.line} kind={transitKind(leg.mode)} color={leg.color} textColor={leg.textColor} small />}>
								<span class="trip-walk small soft">
									<Icon of={icons.Walk} size={17} label={say("mode_walk")} />
									{minutes(legSeconds(leg))}
								</span>
							</Show>
						</>
					)}
				</For>
			</span>
			<TripBar of={r()} />
			<EmissionLine grams={p.grams ?? null} least={p.least === true} />
			<AlertLine of={[...new Map(r().legs.flatMap((l) => here(l.told)).map((t) => [t.alert, t])).values()]} />
		</button>
	);
}

/** A trip, part by part. */
export function TripDetail(p: { of: Route }) {
	const end = () => p.of.legs.at(-1)!;
	return (
		<>
			<For each={p.of.legs}>{(leg) => (isWalk(leg) ? <WalkPart of={leg} /> : <RidePart of={leg} />)}</For>
			<div class="trip-end">
				<span class="figures trip-end-time">{hm(end().arrival)}</span>
				<span class="trip-line">
					<Icon of={icons.Trophy} size={22} class="trip-end-icon" />
				</span>
				<span class="strong trip-end-name">{end().to.name}</span>
			</div>
			<p class="trip-by small soft">Transitous · transitous.org/sources</p>
		</>
	);
}

const WalkPart = (p: { of: Leg }) => (
	<button type="button" class="walk-part tap" onClick={() => showLine(p.of.geometry)}>
		<span class="figures walk-time">{hm(p.of.departure)}</span>
		<span class="trip-line walk-dots" />
		<span class="walk-words body soft">
			<Icon of={icons.Walk} size={20} />
			{say("walk_part", duration(legSeconds(p.of)), String(format().distance(p.of.distanceM ?? 0)))}
		</span>
	</button>
);

function RidePart(p: { of: Leg }) {
	const [open, setOpen] = createSignal(false);
	const leg = () => p.of;
	const late = () => legDelay(leg()) ?? 0;
	return (
		<div class="ride">
			<span class="ride-times">
				<span class="ride-from">
					<span class="figures ride-leaves" data-cancelled={leg().cancelled ? "" : undefined}>
						{hm(leg().departure)}
					</span>
					<Show when={late() !== 0 && leg().scheduledDeparture}>
						{(at) => (
							<span class="small soft" data-cancelled="">
								{hm(at())}
							</span>
						)}
					</Show>
				</span>
				<span class="figures">{hm(leg().arrival)}</span>
			</span>
			<span class="trip-line ride-line" style={{ "--line-color": leg().color ?? undefined }} />
			<button type="button" class="ride-words tap" aria-expanded={leg().stops.length > 0 ? open() : undefined} onClick={() => (leg().stops.length === 0 ? showLine(leg().geometry) : setOpen(!open()))}>
				<span class="strong">{leg().from.name}</span>
				<Show when={leg().from.platform}>{(quay) => <span class="small soft">{say("platform", quay())}</span>}</Show>
				<span class="ride-on">
					<LineBadge line={leg().line} kind={transitKind(leg().mode)} color={leg().color} textColor={leg().textColor} small />
					<span class="body clip-2">{leg().headsign}</span>
				</span>
				<Switch>
					<Match when={leg().cancelled}>
						<span class="label cancelled-word">{say("cancelled")}</span>
					</Match>
					<Match when={leg().realtime}>
						<span class="small ride-live" data-look={late() >= 3 ? "late" : "open"}>
							<Live late={late()} size={14} silent />
							{late() >= 1 ? count("late", late()) : say("on_time")}
						</span>
					</Match>
				</Switch>
				<Show when={here(leg().told).length > 0} fallback={<Show when={leg().told.length > 0}><span role="button" tabindex="0" class="small alert-few tap" onClick={(e) => { e.stopPropagation(); openAlerts(leg()); }}>{count("alerts_few", leg().told.length)}</span></Show>}>
					<AlertLine of={here(leg().told)} onClick={() => openAlerts(leg())} />
				</Show>
				<span class="small soft ride-stops">
					{count("stops", leg().stops.length + 1)} · {duration(legSeconds(leg()))}
					<Show when={leg().stops.length > 0}>
						<Icon of={open() ? icons.Up : icons.Down} size={13} />
					</Show>
				</span>
				<Show when={open()}>
					<For each={leg().stops}>
						{(s) => (
							<span class="ride-stop">
								<span class="figures soft">{s.time === null ? "" : hm(s.time)}</span>
								<span class="small">{s.name}</span>
							</span>
						)}
					</For>
				</Show>
				<span class="strong ride-to">{leg().to.name}</span>
			</button>
		</div>
	);
}

// ----- a stop -----

export function StopHead(p: { of: StopPanel }) {
	const under = () => {
		const away = distanceTo(p.of.position);
		return [away === null ? null : String(format().distance(away)), p.of.asked === null ? null : age(p.of.asked)].filter(Boolean).join(" · ") || null;
	};
	return (
		<TitleHead title={p.of.name} under={under()} onClose={back}>
			<DiscButton icon={icons.Directions} label={say("directions")} look="action" onClick={() => directionsTo({ name: p.of.name, position: p.of.position, kind: p.of.kind, service: null, address: {} })} />
		</TitleHead>
	);
}

export const StopBody = (p: { of: StopPanel }) => (
	<Switch>
		<Match when={p.of.departures.state === "busy"}>
			<WaitingRows count={6} />
		</Match>
		<Match when={p.of.departures.state === "failed" && p.of.departures}>{(f) => <Notice class="notice-first" text={failureText(f().failure)} icon={icons.Offline} action={say("retry")} onAction={() => retryStop(p.of)} />}</Match>
		<Match when={p.of.departures.state === "ready" && p.of.departures.value}>
			{(list) => {
				const shown = () => lines(list()).filter((l) => coming(l).length > 0);
				return (
					<Show when={shown().length > 0} fallback={<Notice class="notice-first" text={say("no_departures")} icon={icons.Clock} />}>
						<For each={shown()}>
							{(l, i) => (
								<>
									<Show when={i() > 0}>
										<Rule from={70} />
									</Show>
									<LineBlock of={l} />
								</>
							)}
						</For>
						<TopoAsk questions={[say("ask_q_disrupted", p.of.name), say("ask_q_home_from", p.of.name)]} />
						<p class="trip-by small soft">{say(list().some((d) => d.realtime) ? "live_explained" : "timetable_only")} · transitous.org/sources</p>
					</Show>
				);
			}}
		</Match>
	</Switch>
);

/** A line at a stop: its next vehicle, and the times of those after it. */
function LineBlock(p: { of: LineBoard }) {
	const next = () => coming(p.of);
	const first = () => next()[0]!;
	const late = () => departureDelay(first()) ?? 0;
	const about = () => [first().stop.platform ? say("platform", first().stop.platform) : null, !first().cancelled && late() >= 1 ? count("late", late()) : null].filter(Boolean).join(" · ");
	return (
		<Show when={next().length > 0}>
			<button type="button" class="line-block tap" onClick={() => void openRun(first())}>
				<span class="line-block-head">
					<span class="line-badge">
						<LineBadge line={p.of.line} kind={p.of.kind} color={p.of.color} textColor={p.of.textColor} />
					</span>
					<span class="line-block-name">
						<span class="row clip-2" data-cancelled={first().cancelled ? "" : undefined}>
							{p.of.headsign ?? p.of.line}
						</span>
						<Show when={about()}>
							<span class="small soft" data-late={late() >= 1 ? "" : undefined}>
								{about()}
							</span>
						</Show>
					</span>
					<Minutes of={first()} />
				</span>
				<Show when={next().length > 1}>
					<span class="line-later figures">
						<For each={next().slice(1, 6)}>{(d) => <span data-cancelled={d.cancelled ? "" : undefined}>{hm(d.time)}</span>}</For>
					</span>
				</Show>
				<AlertLine of={here(p.of.told)} onClick={() => openAlerts(p.of)} />
			</button>
		</Show>
	);
}

// ----- one vehicle's run -----

export const RunHead = (p: { of: RunPanel }) => {
	const d = () => p.of.departure;
	return (
		<header class="run-head">
			<LineBadge line={d().line} kind={transitKind(d().mode)} color={d().color} textColor={d().textColor} />
			<h1 class="title clip-2 run-title">{d().headsign ?? d().line}</h1>
			<DiscButton icon={icons.Close} label={say("close")} onClick={back} />
		</header>
	);
};

export function RunBody(p: { of: RunPanel }) {
	const run = () => (p.of.run.state === "ready" ? p.of.run.value : null);
	/** From the stop one waits at. */
	const stops = (): StopVisit[] => {
		const leg = run();
		if (!leg) return [];
		const all = [leg.from, ...leg.stops, leg.to];
		// A run that goes back and forth all day passes the same stop many times: the passing nearest its own time.
		const near = all.map((s, i) => [s, i] as const).filter(([s]) => quick(s.position, p.of.departure.stop.position) < 200);
		const at = p.of.departure.time;
		const here = near.reduce<readonly [StopVisit, number] | null>((a, b) => (a === null || Math.abs((b[0].time ?? Infinity) - at) < Math.abs((a[0].time ?? Infinity) - at) ? b : a), null);
		return all.slice(here?.[1] ?? 0);
	};
	return (
		<Switch>
			<Match when={p.of.run.state === "busy"}>
				<WaitingRows count={6} />
			</Match>
			<Match when={p.of.run.state === "failed" && p.of.run}>{(f) => <Notice class="notice-first" text={failureText(f().failure)} icon={icons.Offline} />}</Match>
			<Match when={run()}>
				{(leg) => (
					<>
						<Show when={leg().told.length > 0}>
							<Show when={here(leg().told).length > 0} fallback={<button type="button" class="label alert-few tap run-told" onClick={() => openAlerts(leg())}>{count("alerts_few", leg().told.length)}</button>}>
								<AlertLine of={here(leg().told)} class="run-told" onClick={() => openAlerts(leg())} />
							</Show>
						</Show>
						<For each={stops()}>
							{(s, i) => {
								const end = () => i() === 0 || i() === stops().length - 1;
								const past = () => s.time !== null && s.time < now();
								return (
									<button type="button" class="run-stop tap" data-past={past() ? "" : undefined} onClick={() => showStep(s.position)}>
										<span class="figures run-time">{s.time === null ? "" : hm(s.time)}</span>
										<span class="trip-line run-line" data-first={i() === 0 ? "" : undefined} data-last={i() === stops().length - 1 ? "" : undefined} style={{ "--line-color": leg().color ?? undefined }} />
										<span class={`${end() ? "strong" : "body"} run-name`}>{s.name}</span>
									</button>
								);
							}}
						</For>
						<p class="trip-by small soft">{["Transitous", p.of.asked === null ? null : age(p.of.asked)].filter(Boolean).join(" · ")}</p>
					</>
				)}
			</Match>
		</Switch>
	);
}
