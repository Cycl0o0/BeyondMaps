import { Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { hm } from "../core/format.ts";
import { type Departure, departureDelay } from "../core/route.ts";
import type { LineBoard } from "../panels.ts";
import { say } from "../words.ts";
import { minutesTo } from "./clock.ts";
import { Icon, LineBadge } from "./components.tsx";

/** The waves of a real-time forecast: in the color of time, or of delay from three minutes on. */
export const Live = (p: { late: number | null; size: 14 | 15; silent?: boolean }) => <Icon of={icons.Live} size={p.size} label={p.silent ? undefined : say("live")} class={(p.late ?? 0) >= 3 ? "live-late" : "live"} />;

/** When the next vehicle leaves: minutes when it is near, the time when it is not. */
export function Minutes(p: { of: Departure }) {
	const m = () => minutesTo(p.of.time);
	const near = () => m() >= 1 && m() < 60;
	return (
		<Show when={!p.of.cancelled} fallback={<span class="label cancelled-word">{say("cancelled")}</span>}>
			<span class="minutes-line">
				<Show when={p.of.realtime}>
					<Live late={departureDelay(p.of)} size={15} />
				</Show>
				<span class={near() ? "minutes" : "strong"}>{m() >= 60 ? hm(p.of.time) : m() <= 0 ? say("now") : m()}</span>
				<Show when={near()}>
					<span class="small soft">{"\u00a0min"}</span>
				</Show>
			</span>
		</Show>
	);
}

/** Those still to come, or cancelled. */
export const coming = (l: LineBoard): Departure[] => l.next.filter((d) => minutesTo(d.time) >= 0 || d.cancelled);

/** A line and where it goes, with the minutes to its next vehicles. */
export function LineRow(p: { of: LineBoard; onClick: () => void }) {
	const next = () => coming(p.of);
	return (
		<Show when={next()[0]}>
			{(first) => (
				<button type="button" class="line-row tap" onClick={() => p.onClick()}>
					<span class="line-badge">
						<LineBadge line={p.of.line} kind={p.of.kind} color={p.of.color} textColor={p.of.textColor} />
					</span>
					<span class="row clip line-name" data-cancelled={first().cancelled ? "" : undefined}>
						{p.of.headsign ?? p.of.line}
					</span>
					<Show when={p.of.told.some((t) => t.concern === "Here")}>
						<Icon of={icons.WarningFill} size={17} label={say("alerts_mark")} class="line-warned" />
					</Show>
					<span class="line-times">
						<Minutes of={first()} />
						<Show when={next()[1]}>
							{(second) => (
								<span class="small soft" data-cancelled={second().cancelled ? "" : undefined}>
									{say("then_at", minutesTo(second().time) >= 60 ? hm(second().time) : `${Math.max(0, minutesTo(second().time))} min`)}
								</span>
							)}
						</Show>
					</span>
				</button>
			)}
		</Show>
	);
}
