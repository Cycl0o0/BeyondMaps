import { For, Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { type Car, gramsOf, greener, HASHTAG, hint, listGrams, slower, total } from "../core/emissions.ts";
import { MODES, type Route } from "../core/route.ts";
import { ofMode } from "../generated/kinds.ts";
import { openEmissions, setMode } from "../model/directions.ts";
import { chosenRoute, type DirectionsPanel, type EmissionsPanel } from "../panels.ts";
import { valueOf } from "../state/observed.ts";
import { changeSettings, settings } from "../state/settings.ts";
import { format, modeName, say, type Text } from "../words.ts";
import { duration, now } from "./clock.ts";
import { Icon, Pick } from "./components.tsx";

/**
 * What a way emits, as the decree of 2022 on route planners had it shown (ui/EmissionsUi.kt): under each route, the way
 * that emits least when it is reasonable, and for a drive the awareness message with its hashtag. ADEME's figures.
 */

export { listGrams };

/** Timing from now when the routes leave now: a ride's wait counts. */
const startOf = (p: DirectionsPanel): number | null => (p.timing.when === "now" ? now() : null);

const firstOf = (p: DirectionsPanel, mode: Route["mode"]): Route | null => valueOf(p.routes[mode])?.[0] ?? null;

/** Under a route: what it emits, and whether it is the one of the list that emits least. */
export function EmissionLine(p: { grams: number | null; least: boolean }) {
	return (
		<Show when={p.grams !== null}>
			<span class="small emission-line" data-least={p.least ? "" : undefined}>
				<Icon of={icons.Leaf} size={14} />
				{say("co2_of", String(format().carbon(p.grams!)))}
				{p.least ? ` · ${say("co2_least")}` : ""}
			</span>
		</Show>
	);
}

/** Over the drives: the way of going that emits least, when it is not much longer. A touch shows it. */
export function Greener(p: { of: DirectionsPanel; car: Car }) {
	const found = () => {
		const drive = firstOf(p.of, "Drive");
		if (!drive) return null;
		const others = (["Transit", "Cycle", "Walk"] as const).map((m) => firstOf(p.of, m)).filter((r): r is Route => r !== null);
		const best = greener(drive, others, p.car, startOf(p.of));
		const driving = gramsOf(drive, p.car);
		return best && driving !== null ? { ...best, driving, longer: total(best.route, startOf(p.of)) - total(drive, startOf(p.of)) } : null;
	};
	const words: Record<string, Text> = { Transit: "greener_transit", Cycle: "greener_cycle", Walk: "greener_walk" };
	return (
		<Show when={found()}>
			{(g) => (
				<button type="button" class="greener tap" onClick={() => setMode(p.of, g().route.mode)}>
					<Icon of={ofMode[g().route.mode]} size={24} />
					<span class="list-words">
						<span class="label">{say(words[g().route.mode]!, String(format().carbon(g().grams)), String(format().carbon(g().driving)))}</span>
						<span class="small soft">{g().longer >= 60 ? say("greener_longer", duration(g().longer)) : g().longer <= -60 ? say("greener_shorter", duration(-g().longer)) : say("greener_same")}</span>
					</span>
					<Icon of={icons.Forward} size={16} class="soft" />
				</button>
			)}
		</Show>
	);
}

const HINTS: Record<ReturnType<typeof hint>, Text> = { Slower: "hint_slower", Short: "hint_short", Transit: "hint_transit", Share: "hint_share" };

/** Under the drives: the awareness message the decree chose for them, and what 110 instead of 130 would change here. */
export function Awareness(p: { of: DirectionsPanel; car: Car }) {
	const route = () => {
		const r = chosenRoute(p.of);
		return r?.mode === "Drive" ? r : null;
	};
	return (
		<Show when={route()}>
			{(r) => {
				const told = () => hint(r(), firstOf(p.of, "Transit"), p.car, startOf(p.of));
				const less = () => (told() === "Slower" ? slower(r(), p.car) : null);
				return (
					<button type="button" class="awareness tap" onClick={() => openEmissions(p.of)}>
						<Icon of={icons.Leaf} size={20} />
						<span class="list-words">
							<span class="body">{say(HINTS[told()])}</span>
							<span class="strong">{HASHTAG}</span>
							<Show when={less()}>{(s) => <span class="small soft awareness-here">{say("hint_slower_here", duration(s().seconds), String(format().carbon(s().grams)))}</span>}</Show>
							<span class="label tint awareness-more">
								{say("co2_compare")} <Icon of={icons.Forward} size={14} />
							</span>
						</span>
					</button>
				);
			}}
		</Show>
	);
}

/** After every list of routes: where the figures come from, and the comparison of the ways. */
export const EmissionsCredit = (p: { of: DirectionsPanel }) => (
	<button type="button" class="emissions-credit tap small soft" onClick={() => openEmissions(p.of)}>
		<Icon of={icons.Leaf} size={14} />
		<span>{say("co2_credit")}</span>
		<Icon of={icons.Forward} size={14} />
	</button>
);

/** Each way of going for this trip, its grams to scale; the one shown in the accent. Then how it is counted. */
export function EmissionsBody(p: { of: EmissionsPanel }) {
	const d = () => p.of.directions;
	const ways = () =>
		MODES.flatMap((mode) => {
			const route = mode === d().mode ? chosenRoute(d()) : firstOf(d(), mode);
			const grams = route ? gramsOf(route, settings().car) : null;
			return grams === null ? [] : [{ mode, grams }];
		});
	const most = () => Math.max(1, ...ways().map((w) => w.grams));
	return (
		<>
			<div class="emission-ways">
				<For each={ways()}>
					{(w) => (
						<div class="emission-way" data-on={w.mode === d().mode ? "" : undefined} role="img" aria-label={`${modeName(w.mode)} : ${say("co2_of", String(format().carbon(w.grams)))}`}>
							<Icon of={ofMode[w.mode]} size={22} />
							<span class="emission-track">
								<span class="emission-bar" style={{ width: `max(10px, ${(w.grams / most()) * 100}%)` }} />
							</span>
							<span class="figures emission-value">{String(format().carbon(w.grams))}</span>
						</div>
					)}
				</For>
			</div>
			<Pick
				title={say("co2_car")}
				options={[
					["Combustion", say("co2_car_combustion")],
					["Electric", say("co2_car_electric")],
				]}
				chosen={settings().car}
				onPick={(car) => changeSettings({ car })}
			/>
			<p class="body soft emission-how">{say("co2_how")}</p>
			<p class="small soft emission-how">{say("co2_source")}</p>
		</>
	);
}
