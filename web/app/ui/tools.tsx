import { createMemo, For, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { bearing, distance, length } from "../core/geodesy.ts";
import { decimal, type LatLon } from "../core/latlon.ts";
import type { TravelMode } from "../core/route.ts";
import { ofKind, ofMode } from "../generated/kinds.ts";
import { shownBands } from "../map/reach.ts";
import { directionsFrom } from "../model/directions.ts";
import { back } from "../model/stack.ts";
import { kindOfStop, measureBack, notable, openMeasure, openReach, reach, surfaceOf } from "../model/tools.ts";
import type { MeasurePanel, ReachPanel } from "../panels.ts";
import { shades } from "../state/look.ts";
import { settings } from "../state/settings.ts";
import { compass, count, failureText, format, modeName, say } from "../words.ts";
import { HillChart } from "./charts.tsx";
import { arrows, type Cell, Cells, Heading, Icon, IconDisc, ListRow, Notice, Pick, TitleHead, WaitingRows, WordButton } from "./components.tsx";

/** The tools that start from a point of the map (ui/ToolsUi.kt). */
export const PointTools = (p: { at: LatLon; name: string | null }) => (
	<div class="point-tools">
		<WordButton text={say("reach")} icon={icons.Timer} onClick={() => openReach(p.at, p.name)} />
		<WordButton text={say("measure")} icon={icons.Ruler} onClick={() => openMeasure(p.at)} />
	</div>
);

// ----- how far -----

const WAYS: TravelMode[] = ["Transit", "Walk", "Cycle", "Drive"];

export const ReachHead = (p: { of: ReachPanel }) => <TitleHead title={say("reach")} under={say("reach_from", p.of.name ?? say("my_position"))} onClose={back} />;

export function ReachBody(p: { of: ReachPanel }) {
	let ways!: HTMLDivElement;
	const answer = () => (p.of.reach.state === "ready" ? p.of.reach.value : null);
	const bands = () => shownBands(shades(), settings().base === "Mapbox");
	const far = createMemo(() => notable(answer()?.stops ?? []));
	return (
		<>
			<div class="ways" role="radiogroup" aria-label={say("directions")} ref={ways} onKeyDown={(e) => arrows(e, ways)}>
				<For each={WAYS}>
					{(mode) => (
						<button
							type="button"
							role="radio"
							class="way tap"
							aria-checked={p.of.mode === mode}
							tabIndex={p.of.mode === mode ? 0 : -1}
							aria-label={modeName(mode)}
							title={modeName(mode)}
							onClick={() => {
								p.of.mode = mode;
								void reach(p.of);
							}}
						>
							<Icon of={ofMode[mode]} size={24} />
						</button>
					)}
				</For>
			</div>
			<Pick
				title={say("reach_time")}
				options={[15, 30, 45, 60].map((m) => [m, `${m} min`])}
				chosen={p.of.minutes}
				onPick={(m) => {
					p.of.minutes = m;
					void reach(p.of);
				}}
			/>
			<Switch>
				<Match when={p.of.reach.state === "busy"}>
					<WaitingRows count={3} />
				</Match>
				<Match when={p.of.reach.state === "failed" && p.of.reach}>{(f) => <Notice class="notice-first" text={failureText(f().failure)} icon={icons.Offline} action={say("retry")} onAction={() => void reach(p.of)} />}</Match>
				<Match when={answer()}>
					{(r) => (
						<>
							<ul class="bands">
								<For each={r().bands}>
									{(m, i) => (
										<li class="figures">
											<span class="band" style={{ background: bands()[i()] }} />
											{m} min
										</li>
									)}
								</For>
							</ul>
							<Show when={r().mode === "Transit"} fallback={<p class="reach-note small soft">{say(r().mode === "Drive" ? "reach_drive_note" : "reach_note")}</p>}>
								<Heading text={count("stops_reached", r().stops.length, format().count(r().stops.length))} class="reach-stops" />
								<For each={far()}>
									{(s) => (
										<ListRow
											title={s.name}
											lead={<IconDisc icon={ofKind[kindOfStop(s.modes)]} look="quiet" />}
											trailing={<span class="figures">{s.minutes} min</span>}
											onClick={() => directionsFrom(p.of.from, p.of.name, { name: s.name, position: s.at, kind: kindOfStop(s.modes), service: null, address: {} }, "Transit")}
										/>
									)}
								</For>
								<p class="reach-note small soft">{say("reach_transit_note")} · transitous.org/sources</p>
							</Show>
						</>
					)}
				</Match>
			</Switch>
		</>
	);
}

// ----- measuring -----

export const MeasureHead = (p: { of: MeasurePanel }) => (
	<TitleHead title={p.of.points.length > 1 ? String(format().distance(length(p.of.points))) : say("measure")} under={p.of.points.length > 1 ? count("points", p.of.points.length) : say("measure_how")} onClose={back} />
);

/** Square meters, hectares or square kilometers. */
function surface(m2: number): string {
	const f = format();
	return m2 < 10_000 ? `${f.count(Math.round(m2))}\u00a0m²` : m2 < 1_000_000 ? `${f.decimal(m2 / 10_000, 1)}\u00a0ha` : `${f.decimal(m2 / 1_000_000, 2)}\u00a0km²`;
}

export function MeasureBody(p: { of: MeasurePanel }) {
	const first = () => p.of.points[0]!;
	const last = () => p.of.points.at(-1)!;
	const climb = (of: NonNullable<MeasurePanel["profile"]>) => say("climb", String(format().elevation(of.climb)), String(format().elevation(of.descent)));
	const cells = (): Cell[] => {
		const towards = bearing(first(), last());
		const many = p.of.points.length > 2;
		return [
			...(many ? [{ name: say("straight"), value: () => String(format().distance(distance(first(), last()))) }] : []),
			{ name: say("heading"), value: () => `${Math.round(towards)}° ${compass(towards)}` },
			...(many ? [{ name: say("area"), value: () => surface(surfaceOf(p.of.points)) }] : []),
		];
	};
	return (
		<Show when={p.of.points.length > 1}>
			<div class="actions">
				<WordButton class="measure-button" text={say("undo")} icon={icons.Back} onClick={() => measureBack(p.of)} />
				<WordButton
					class="measure-button"
					text={say("directions")}
					icon={icons.Directions}
					onClick={() => directionsFrom(first(), null, { name: decimal(last()), position: last(), kind: "Place", service: null, address: {} }, "Walk")}
				/>
			</div>
			<Cells of={cells()} />
			<Show when={p.of.profile}>
				{(profile) => (
					<div class="measure-hills">
						<HillChart of={profile()} described={`${say("hills")} : ${climb(profile())}`} />
						<p class="small soft measure-climb">{climb(profile())}</p>
					</div>
				)}
			</Show>
		</Show>
	);
}
